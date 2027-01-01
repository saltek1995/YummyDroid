package me.yummydroid.buildlogic;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.Collection;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import org.objectweb.asm.ClassReader;

/** Both hosts use the same class references and deterministic JAR layout. */
public final class MaterialIconArchive {
    private static final int CONSTANT_CLASS = 7;

    private MaterialIconArchive() {}

    // Icon getters are static calls. Follow owners including delegates to AutoMirrored.
    public static void collectReferences(ZipFile jar, ZipEntry entry, Collection<String> pending) throws IOException {
        ClassReader reader;
        try (InputStream source = jar.getInputStream(entry)) {
            reader = new ClassReader(source);
        }
        char[] buffer = new char[reader.getMaxStringLength()];
        for (int index = 1; index < reader.getItemCount(); index++) {
            int offset = reader.getItem(index);
            if (offset == 0 || reader.readByte(offset - 1) != CONSTANT_CLASS) continue;
            String owner = reader.readUTF8(offset, buffer);
            if (owner.startsWith("androidx/compose/material/icons/")) pending.add(owner + ".class");
        }
    }

    public static void writeSelected(ZipFile jar, File target, Set<String> selected) throws IOException {
        try (ZipOutputStream output = new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(target.toPath())))) {
            var entries = jar.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                // Preserve notices and resources. The full Kotlin module index refers to removed classes.
                if (entry.isDirectory() || name.endsWith(".kotlin_module")) continue;
                if (name.endsWith(".class") && !selected.contains(name)) continue;
                ZipEntry copy = new ZipEntry(name);
                copy.setTime(0L);
                output.putNextEntry(copy);
                try (InputStream input = jar.getInputStream(entry)) {
                    input.transferTo(output);
                }
                output.closeEntry();
            }
        }
    }
}
