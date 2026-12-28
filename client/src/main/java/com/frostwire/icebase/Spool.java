package com.frostwire.icebase;

import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.security.MessageDigest;
import java.util.*;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

final class Spool {
    static final int MAX = 32, BYTES = 65536;
    static final long AGE = 7L * 86400000;
    private final Path dir;
    private final Set<Path> deferred = new HashSet<>();
    private final boolean posix;

    Spool(Config c) throws Exception {
        String scope = c.url.getScheme() + "://" + c.url.getAuthority() + "/" + c.app + "/" + c.environment;
        dir = Paths.get(c.spool).resolve("queue-" + digest(scope.getBytes(US_ASCII)));
        posix = dir.getFileSystem().supportedFileAttributeViews().contains("posix");
    }

    private static String digest(byte[] body) throws Exception {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(
            MessageDigest.getInstance("SHA-256").digest(body));
    }

    private void prepare() throws IOException {
        if (posix) {
            Set<PosixFilePermission> mode = PosixFilePermissions.fromString("rwx------");
            Files.createDirectories(dir, PosixFilePermissions.asFileAttribute(mode));
            if (!Files.isDirectory(dir, NOFOLLOW_LINKS)) throw new IOException();
            // Always set: this fails for a folder that belongs to somebody else. Services and
            // containers often have a home that isn't theirs, so its owner says nothing.
            Files.setPosixFilePermissions(dir, mode);
        } else {
            Files.createDirectories(dir);
            if (!Files.isDirectory(dir, NOFOLLOW_LINKS)) throw new IOException();
            AclFileAttributeView acl = Files.getFileAttributeView(dir, AclFileAttributeView.class, NOFOLLOW_LINKS);
            if (acl == null) throw new IOException();
            AclEntry owner = AclEntry.newBuilder().setType(AclEntryType.ALLOW)
                .setPrincipal(acl.getOwner()).setPermissions(EnumSet.allOf(AclEntryPermission.class))
                .setFlags(AclEntryFlag.FILE_INHERIT, AclEntryFlag.DIRECTORY_INHERIT).build();
            acl.setAcl(Collections.singletonList(owner));
        }
    }

    private List<Path> scan(boolean purge) throws IOException {
        List<Path> files = new ArrayList<>();
        long now = System.currentTimeMillis();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir)) {
            for (Path p : stream) {
                String name = p.getFileName().toString();
                boolean tmp = name.endsWith(".tmp");
                if (!tmp && !name.matches("[a-zA-Z0-9_-]{43}\\.json")) continue;
                try {
                    BasicFileAttributes a = Files.readAttributes(p, BasicFileAttributes.class, NOFOLLOW_LINKS);
                    long age = now - a.lastModifiedTime().toMillis();
                    if (purge || !a.isRegularFile() || age > AGE || age < -60000 || a.size() > BYTES || tmp)
                        Files.deleteIfExists(p);
                    else if (files.size() < MAX) files.add(p);
                    else Files.deleteIfExists(p);
                } catch (NoSuchFileException ignored) {}
            }
        }
        files.sort(Comparator.comparingLong(p -> p.toFile().lastModified()));
        return files;
    }

    synchronized void clear() {
        deferred.clear();
        try { if (Files.isDirectory(dir, NOFOLLOW_LINKS)) { prepare(); scan(true); } }
        catch (Exception ignored) {}
    }

    synchronized void defer(String json) throws Exception {
        deferred.add(save(json));
    }

    synchronized Path save(String json) throws Exception {
        byte[] data = json.getBytes(US_ASCII);
        if (data.length > BYTES) throw new IOException();
        prepare();
        List<Path> files = scan(false);
        if (files.size() >= MAX) {
            Files.delete(files.get(0));
            deferred.remove(files.get(0));
        }
        Path target = dir.resolve(digest(data) + ".json");
        Path tmp = Files.createTempFile(dir, "pending-", ".tmp");
        try {
            Files.write(tmp, data, StandardOpenOption.WRITE, NOFOLLOW_LINKS);
            return Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE);
        } finally { Files.deleteIfExists(tmp); }
    }

    synchronized Path first() throws IOException {
        prepare();
        List<Path> files = scan(false);
        for (Path file : files) if (!deferred.contains(file)) return file;
        return null;
    }

    String read(Path file) throws Exception {
        byte[] data = new byte[BYTES];
        try (InputStream input = Files.newInputStream(file, NOFOLLOW_LINKS)) {
            int n = 0;
            while (n < data.length) {
                int k = input.read(data, n, data.length - n);
                if (k < 0) break;
                n += k;
            }
            data = Arrays.copyOf(data, n);
        }
        return file.getFileName().toString().equals(digest(data) + ".json") ? new String(data, US_ASCII) : null;
    }
}
