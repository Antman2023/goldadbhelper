package android.system;

/** Symbolic test bits only. No native operations. */
public final class OsConstants {
    public static final int O_RDONLY = 1, O_NONBLOCK = 2, O_NOFOLLOW = 4, O_WRONLY = 8,
            O_CREAT = 16, O_EXCL = 32, S_IFMT = 255, S_IFREG = 1, S_IFDIR = 2,
            ENOENT = 2, EEXIST = 17, SEEK_SET = 0, F_SETFD = 2, FD_CLOEXEC = 1;
    public static int O_CLOEXEC = 64;
}
