package android.system;

import java.io.FileDescriptor;

/** Emulates the API 29 public surface. Deliberately has no fcntlInt. */
public final class Os {
    public static int flags;
    public static FileDescriptor open(String path, int bits, int mode) {
        flags = bits;
        return new FileDescriptor();
    }
    public static int read(FileDescriptor fd, byte[] b, int start, int count) { return 0; }
    public static int write(FileDescriptor fd, byte[] b, int start, int count) { return count; }
    public static Stat fstat(FileDescriptor fd) { return new Stat(); }
    public static Stat lstat(String path) { return new Stat(); }
    public static void fsync(FileDescriptor fd) {}
    public static void close(FileDescriptor fd) {}
    public static long lseek(FileDescriptor fd, long offset, int whence) { return offset; }
    public static void mkdir(String path, int mode) {}
    public static void remove(String path) {}
    public static final class Stat {
        public long st_dev, st_ino, st_size, st_uid, st_gid, st_mtime, st_ctime;
        public long st_mode = OsConstants.S_IFDIR;
    }
}
