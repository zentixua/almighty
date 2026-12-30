package ua.zentix.almighty.client.diagnose;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class DiagnosePartTest {
    @Test
    void thePersonsHomeFolderIsNotTold() {
        assertEquals("-Xlog:file=~/gc.log -Xmx4G", DiagnosePart.withoutHome("-Xlog:file=/home/alex/gc.log -Xmx4G", "/home/alex"));
        assertEquals("~\\a ~/a", DiagnosePart.withoutHome("C:\\Users\\Alex\\a C:/Users/Alex/a", "C:\\Users\\Alex"));
        assertEquals("-Xmx4G", DiagnosePart.withoutHome("-Xmx4G", ""));
    }
}
