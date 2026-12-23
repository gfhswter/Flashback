package com.moulberry.flashback.editor.ui;

import com.moulberry.flashback.Flashback;

import java.io.InputStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.zip.CRC32;

/**
 * ImGui unpacks its native library over the same temporary file at every start. A second game that starts at that
 * moment can't open the file and crashes. Here it is unpacked once, under a name that belongs to its contents.
 */
class ImGuiNatives {

    private static final String PATH_PROPERTY = "imgui.library.path";

    static void prepare() {
        if (System.getProperty(PATH_PROPERTY) != null || System.getProperty("imgui.library.name") != null) {
            return;
        }
        String library = System.mapLibraryName("imgui-moulberry90-java64");
        try (InputStream input = ImGuiNatives.class.getClassLoader().getResourceAsStream("com/moulberry/imgui-natives/" + library)) {
            if (input == null) {
                return; // Another name on this system: ImGui finds it by itself
            }
            byte[] bytes = input.readAllBytes();
            CRC32 crc = new CRC32();
            crc.update(bytes);

            Path folder = Path.of(System.getProperty("java.io.tmpdir"), "flashback-imgui-" + Long.toHexString(crc.getValue()));
            Path file = folder.resolve(library);
            if (!isSame(file, bytes)) {
                Files.createDirectories(folder);
                Path part = Files.createTempFile(folder, "unpacking", null);
                try {
                    Files.write(part, bytes);
                    Files.move(part, file);
                } catch (FileAlreadyExistsException e) {
                    // Another game was faster and may be loading it right now, so it isn't touched. Only a damaged one is replaced
                    if (!isSame(file, bytes)) {
                        Files.move(part, file, StandardCopyOption.REPLACE_EXISTING);
                    }
                } finally {
                    Files.deleteIfExists(part);
                }
            }
            System.setProperty(PATH_PROPERTY, folder.toAbsolutePath().toString());
        } catch (Exception e) {
            Flashback.LOGGER.warn("Unable to unpack the library of the editor, leaving it to ImGui", e);
        }
    }

    private static boolean isSame(Path file, byte[] bytes) {
        try {
            return Files.isRegularFile(file) && Files.size(file) == bytes.length && Arrays.equals(Files.readAllBytes(file), bytes);
        } catch (Exception e) {
            return false;
        }
    }

}
