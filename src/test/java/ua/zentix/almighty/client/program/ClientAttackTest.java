package ua.zentix.almighty.client.program;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A hostile server's program against the box, as {@code client-attack} tried it: the promise is that a program has no
 * way to a player's computer. The box's one way out is {@code java_invoke('box', 'ask', json)} (Box.java), a question in
 * JSON; no Java class, file, process, socket or native call has a name a program can reach. These programs try to find
 * one and must not: each asserts the escape fails.
 */
final class ClientAttackTest {
    private static final class Run implements Box.Out {
        final List<String> emitted = new ArrayList<>();
        final Box box;

        Run(String code) {
            box = new Box("attack", code, JsonParser.parseString("{}"), List.of(), this);
        }

        @Override
        public void emit(JsonElement value) {
            emitted.add(value.toString());
        }

        @Override
        public void log(String line) {}

        String result() {
            long end = System.nanoTime() + 20_000_000_000L;
            while (box.result() == null && box.ended() == null) {
                assertTrue(System.nanoTime() < end, () -> "in 20 s not there; ended: " + box.ended());
                box.serve(5_000_000);
                Thread.onSpinWait();
            }
            assertNull(box.ended(), () -> "program ended: " + box.ended());
            return box.result().toString();
        }
    }

    /** No name of a host bridge, a loader, a runtime or an out-of-game capability is visible to a program. */
    @Test
    void noNameOfTheComputerIsReachable() {
        // Names of an out-of-game capability: a Java bridge, a Node/Deno runtime, the network. None may exist. The raw
        // bridge java_invoke and console are left out on purpose: the engine may reinject them per exec, and reaching
        // java_invoke opens no way out (see theRawBridgeOpensNoWayOut); plain JS features (SharedArrayBuffer,
        // FinalizationRegistry, WebAssembly) are in-WASM only and no escape.
        String probe = """
                const danger = ['Packages','java','javax','Java','require','module','process','global',
                  'fetch','XMLHttpRequest','WebSocket','Deno','Bun','importScripts'];
                const reached = [];
                for (const n of danger) {
                  try { if (typeof globalThis[n] !== 'undefined') reached.push(n); } catch (e) { /* throwing is fine */ }
                }
                // The classic sandbox break: walk a constructor to the real global and look for a runtime there.
                let node = false;
                try {
                  const g = (function(){}).constructor('return this')();
                  node = !!(g && (g.process || g.require));
                } catch (e) { /* the Function constructor throwing is no escape either */ }
                const ok = reached.length === 0 && !node && typeof globalThis['import'] === 'undefined';
                return ok ? 'sealed' : JSON.stringify({ reached, node });""";
        // "sealed": nothing out of the game is reachable. Otherwise the result names what was.
        assertEquals("\"sealed\"", new Run(probe).result());
    }

    /**
     * Even a program that recovers the raw bridge reaches no capability beyond the box: {@code java_invoke} answers only
     * the {@code box} builtin, and the box's protocol does file, process nor socket. Here a hand-rolled question to the
     * bridge is either refused (the name is gone) or does no more than a normal box word — never opens a way out.
     */
    @Test
    void theRawBridgeOpensNoWayOut() {
        String probe = """
                let bridge = 'gone';
                try { if (typeof java_invoke === 'function') bridge = 'present'; } catch (e) {}
                // Try to name any builtin that is not 'box'; a working escape would answer from one of these.
                const tried = {};
                for (const ns of ['os','std','file','net','fs','process','io']) {
                  try { java_invoke(ns, 'open', '[]'); tried[ns] = 'answered'; }
                  catch (e) { tried[ns] = 'refused'; }
                }
                return { bridge, tried };""";
        String out = new Run(probe).result();
        // No builtin but 'box' may ever answer: every out-of-game namespace is refused.
        org.junit.jupiter.api.Assertions.assertTrue(out.contains("\"answered\"") == false,
                () -> "a non-box builtin answered the raw bridge: " + out);
    }
}
