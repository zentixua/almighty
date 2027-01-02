package ua.zentix.almighty.client.voice;

import com.sun.jna.Function;
import com.sun.jna.NativeLibrary;
import com.sun.jna.NativeLong;
import com.sun.jna.Platform;
import com.sun.jna.Pointer;
import com.sun.jna.platform.mac.CoreFoundation;
import com.sun.jna.platform.win32.User32;
import com.sun.jna.platform.win32.WinDef;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * The languages of the keyboard layouts set up on this computer, as the system itself names them: a layout's language is
 * the system's word, never ours. Java knows only the layout in use, and only through AWT, which the game runs without;
 * GLFW and SDL tell none. So the system is asked through JNA, which the game ships on every version.
 */
final class KeyboardLayouts {
    private static final Logger LOG = LoggerFactory.getLogger("Almighty voice");
    /** {@code XkbUseCoreKbd}, {@code XkbGroupNamesMask} and {@code XkbNumKbdGroups} of {@code X11/extensions/XKB.h}. */
    private static final int CORE_KEYBOARD = 0x100, GROUP_NAMES = 1 << 12, GROUPS = 4;
    /** The atoms before {@code groups} in {@code XkbNamesRec}: five names, 16 virtual modifiers, 32 indicators. */
    private static final int BEFORE_GROUPS = 5 + 16 + 32;

    private KeyboardLayouts() {}

    /**
     * Language tags or ISO 639 codes, in the system's order; empty where it does not tell. On the client thread: macOS ends a
     * program that asks for its input sources on any but the main one.
     */
    static List<String> languages() {
        try {
            return switch (Platform.getOSType()) {
                case Platform.WINDOWS -> windows();
                case Platform.MAC -> mac();
                case Platform.LINUX -> linux();
                default -> List.of();
            };
        } catch (Exception | LinkageError e) {
            // A system without the library, a display or the list of layouts: the other sources stay.
            LOG.info("The keyboard layouts could not be read: {}", e.toString());
            return List.of();
        }
    }

    /** The layouts loaded for this session; the low word of each is its language, whose name Windows gives. */
    private static List<String> windows() {
        WinDef.HKL[] layouts = new WinDef.HKL[User32.INSTANCE.GetKeyboardLayoutList(0, null)];
        int count = layouts.length == 0 ? 0 : User32.INSTANCE.GetKeyboardLayoutList(layouts.length, layouts);
        Function name = Function.getFunction("kernel32", "LCIDToLocaleName");
        List<String> languages = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            char[] tag = new char[85]; // LOCALE_NAME_MAX_LENGTH
            int length = name.invokeInt(new Object[]{layouts[i].getLanguageIdentifier(), tag, tag.length, 0});
            if (length > 1) languages.add(new String(tag, 0, length - 1));
        }
        return languages;
    }

    /**
     * The input sources switched on (Text Input Sources). Each lists the languages it can write, dozens for a Latin layout;
     * the first is the one it is meant for, by Apple's header.
     */
    private static List<String> mac() {
        NativeLibrary carbon = NativeLibrary.getInstance("Carbon");
        Pointer key = constant(carbon, "kTISPropertyInputSourceLanguages"), category = constant(carbon, "kTISPropertyInputSourceCategory");
        CoreFoundation.CFStringRef keyboard = new CoreFoundation.CFStringRef(constant(carbon, "kTISCategoryKeyboardInputSource"));
        Function property = carbon.getFunction("TISGetInputSourceProperty");
        Pointer list = carbon.getFunction("TISCreateInputSourceList").invokePointer(new Object[]{null, (byte) 0});
        if (list == null) return List.of();
        CoreFoundation.CFArrayRef sources = new CoreFoundation.CFArrayRef(list);
        try {
            List<String> languages = new ArrayList<>();
            for (int i = 0; i < sources.getCount(); i++) {
                Pointer source = sources.getValueAtIndex(i), of = property.invokePointer(new Object[]{source, key});
                Pointer kind = property.invokePointer(new Object[]{source, category});
                // The character viewer and dictation stand in the list too.
                if (of == null || kind == null || !CoreFoundation.INSTANCE.CFEqual(new CoreFoundation.CFStringRef(kind), keyboard)) continue;
                CoreFoundation.CFArrayRef written = new CoreFoundation.CFArrayRef(of);
                if (written.getCount() > 0) languages.add(new CoreFoundation.CFStringRef(written.getValueAtIndex(0)).stringValue());
            }
            return languages;
        } finally {
            sources.release();
        }
    }

    private static Pointer constant(NativeLibrary library, String name) {
        return library.getGlobalVariableAddress(name).getPointer(0);
    }

    /**
     * The keymap's groups, named as the system's list of layouts describes them, which has the languages of each. X11 and, under
     * Wayland, Xwayland, which takes over the desktop's keymap with its names but not {@code _XKB_RULES_NAMES}.
     */
    private static List<String> linux() throws Exception {
        List<String> groups = groups();
        LOG.info("TRIAL groups {} display {} root {}", groups, System.getenv("DISPLAY"), System.getenv("XKB_CONFIG_ROOT"));
        if (groups.isEmpty()) return List.of();
        String root = System.getenv("XKB_CONFIG_ROOT");
        return described(Path.of(root == null ? "/usr/share/X11/xkb" : root, "rules", "evdev.xml"), groups);
    }

    private static List<String> groups() {
        NativeLibrary x = NativeLibrary.getInstance("X11");
        Pointer display = x.getFunction("XOpenDisplay").invokePointer(new Object[]{null});
        if (display == null) return List.of();
        try {
            Pointer keyboard = x.getFunction("XkbGetMap").invokePointer(new Object[]{display, 0, CORE_KEYBOARD});
            if (keyboard == null) return List.of();
            List<String> groups = new ArrayList<>();
            if (x.getFunction("XkbGetNames").invokeInt(new Object[]{display, GROUP_NAMES, keyboard}) == 0) {
                // XkbDescRec: the display, 8 bytes of numbers, then pointers, the fifth of them to the names.
                Pointer names = keyboard.getPointer(com.sun.jna.Native.POINTER_SIZE * 5L + 8);
                for (int i = 0; i < GROUPS; i++) {
                    NativeLong atom = names.getNativeLong((long) (BEFORE_GROUPS + i) * NativeLong.SIZE);
                    if (atom.longValue() == 0) continue;
                    Pointer name = x.getFunction("XGetAtomName").invokePointer(new Object[]{display, atom});
                    if (name == null) continue;
                    groups.add(name.getString(0, "UTF-8"));
                    x.getFunction("XFree").invokeInt(new Object[]{name});
                }
            }
            x.getFunction("XkbFreeKeyboard").invokeVoid(new Object[]{keyboard, 0, 1});
            return groups;
        } finally {
            x.getFunction("XCloseDisplay").invokeInt(new Object[]{display});
        }
    }

    /** The languages of these layouts and variants in the system's list; a variant without its own has its layout's. */
    static List<String> described(Path list, List<String> names) throws Exception {
        DocumentBuilderFactory xml = DocumentBuilderFactory.newDefaultInstance();
        xml.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
        NodeList items;
        try (var in = Files.newInputStream(list)) {
            items = xml.newDocumentBuilder().parse(in).getElementsByTagName("configItem");
        }
        List<String> languages = new ArrayList<>();
        for (String name : names) {
            for (int i = 0; i < items.getLength(); i++) {
                Element item = (Element) items.item(i);
                String parent = item.getParentNode().getNodeName();
                boolean variant = parent.equals("variant");
                if (!variant && !parent.equals("layout") || !name.equals(text(item, "description"))) continue;
                NodeList codes = item.getElementsByTagName("iso639Id");
                if (codes.getLength() == 0 && variant) {
                    // variant, variantList, layout, whose first child element is its configItem
                    Element layout = (Element) item.getParentNode().getParentNode().getParentNode();
                    codes = ((Element) layout.getElementsByTagName("configItem").item(0)).getElementsByTagName("iso639Id");
                }
                for (int c = 0; c < codes.getLength(); c++) languages.add(codes.item(c).getTextContent().strip());
                break;
            }
        }
        return languages;
    }

    private static String text(Element in, String tag) {
        Node node = in.getElementsByTagName(tag).item(0);
        return node == null ? null : node.getTextContent().strip();
    }
}
