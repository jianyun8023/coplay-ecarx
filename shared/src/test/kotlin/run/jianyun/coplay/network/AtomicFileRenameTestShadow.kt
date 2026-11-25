package run.jianyun.coplay.network

import android.util.AtomicFile
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

@Implements(AtomicFile::class)
class AtomicFileRenameTestShadow {
    companion object {
        @JvmStatic
        @Implementation
        fun rename(source: File, target: File) {
            if (target.isDirectory) Files.delete(target.toPath())
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }
}
