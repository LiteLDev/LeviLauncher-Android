package org.levimc.launcher.core.content.world;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.OutputStream;

public final class WorldExportFile {
    private static final String PREFIX = "world-export-", SUFFIX = ".tmp";

    @FunctionalInterface
    public interface Writer {
        void write(OutputStream out) throws IOException;
    }

    private WorldExportFile() {}

    public static File prepare(File cacheDir, Writer writer, boolean requireNonEmpty)
            throws IOException {
        File file = File.createTempFile(PREFIX, SUFFIX, cacheDir);
        boolean complete = false;
        try {
            try (OutputStream out = new BufferedOutputStream(new FileOutputStream(file))) {
                writer.write(out);
            }
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            if (requireNonEmpty && file.length() == 0) throw new IOException("Empty image export");
            complete = true;
            return file;
        } finally {
            if (!complete) discard(file);
        }
    }

    public static File restore(File cacheDir, String name) {
        if (name == null || !name.startsWith(PREFIX) || !name.endsWith(SUFFIX)
                || !name.equals(new File(name).getName())) return null;
        File file = new File(cacheDir, name);
        return file.isFile() ? file : null;
    }

    public static void copy(File file, OutputStream out, boolean requireNonEmpty) throws IOException {
        if (file == null || !file.isFile()) throw new IOException("Prepared export is missing; please try again");
        long length = file.length();
        if (requireNonEmpty && length == 0) throw new IOException("Empty image export");
        long copied = 0;
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] buffer = new byte[65536];
            int count;
            while ((count = in.read(buffer)) != -1) {
                out.write(buffer, 0, count);
                copied += count;
            }
        }
        if (copied != length) throw new IOException("Incomplete export");
        out.flush();
    }

    public static void discard(File file) {
        if (file != null) file.delete();
    }
}
