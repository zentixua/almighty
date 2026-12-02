package ua.zentix.almighty.gametest;

import java.lang.annotation.ElementType;
import java.lang.annotation.Repeatable;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * E3.8 (ADR-2): the GameTest it marks performs a command of effect kind {@link #kind} and reverts it, backing that kind's
 * {@code undoable: journal} in the effect tables. {@link #command} is a command of that kind as the test writes it
 * ({@code {p}} stands for a player; places are relative): {@code GmUndoKindGameTests.everyJournalKindHasATest} reads it
 * through the effect reader, for that player's own request when {@link #self}, and fails when it is not that kind and
 * journal, or when a kind the table marks journal has no marked test.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
@Repeatable(UndoCase.List.class)
@interface UndoCase {
    String kind();

    String command();

    boolean self() default false;

    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.METHOD)
    @interface List {
        UndoCase[] value();
    }
}
