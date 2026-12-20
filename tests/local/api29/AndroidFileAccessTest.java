import android.system.Os;
import io.github.devicebridge.core.AndroidFileAccess;
import java.io.IOException;
import static android.system.OsConstants.*;

public final class AndroidFileAccessTest {
    private static void requireFlags(int expected) {
        if ((Os.flags & expected) != expected) throw new AssertionError("Missing flags: " + expected);
    }
    public static void main(String[] args) throws Exception {
        AndroidFileAccess fs = new AndroidFileAccess();
        fs.close(fs.openDirectory("selected"));
        requireFlags(O_CLOEXEC | O_NOFOLLOW | O_NONBLOCK | O_RDONLY);
        fs.close(fs.readOnly("source"));
        requireFlags(O_CLOEXEC | O_NOFOLLOW | O_NONBLOCK | O_RDONLY);
        fs.close(fs.createExclusive("destination"));
        requireFlags(O_CLOEXEC | O_EXCL | O_CREAT | O_WRONLY);
        O_CLOEXEC = 0;
        try {
            new AndroidFileAccess();
            throw new AssertionError("Missing both close-on-exec mechanisms must fail closed");
        } catch (IOException expected) {
            if (!(expected.getCause() instanceof NoSuchMethodException)) throw expected;
        }
        System.out.println("AndroidFileAccessTest: API 29 public file flags and missing capability checks passed");
    }
}
