package org.nevermute.android.transport;

import java.io.IOException;
import org.junit.Test;
import static org.junit.Assert.*;

public class TorrentEnginePathTest {
    @Test public void nativeWindowsAndPosixPathsHaveTheSamePackageForm() throws Exception {
        assertEquals("publication/config/post.json",TorrentEngine.normalizeNativePath("publication\\config\\post.json",'\\'));
        assertEquals("publication/config/post.json",TorrentEngine.normalizeNativePath("publication/config/post.json",'\\'));
        assertEquals("publication/config/post.json",TorrentEngine.normalizeNativePath("publication/config/post.json",'/'));
        String root="a".repeat(64)+"."+"b".repeat(64)+"."+"c".repeat(40);
        assertEquals(root+"/preview/text.md",TorrentEngine.normalizeNativePath(root+"\\preview\\text.md",'\\'));
    }
    @Test public void normalizationDoesNotPermitTraversalOrAbsolutePaths() throws Exception {
        String[] invalid={"", "../file", "root/../../file", "root//file", "root/./file", "root/../file", "/absolute/file", "C:/file", "C:\\file", "\\\\server\\share\\file", "\\rooted\\file", "root\\..\\file", "root\\.\\file", "root/\0file"};
        for(char separator:new char[]{'/', '\\'})for(String path:invalid){
            try{TorrentEngine.normalizeNativePath(path,separator);fail("Accepted unsafe native path: "+path+" with separator "+separator);}catch(IOException expected){}
        }
        try{TorrentEngine.normalizeNativePath(null,'\\');fail("Accepted null path");}catch(IOException expected){}
        try{TorrentEngine.normalizeNativePath("root\\file",'/');fail("Backslash in a POSIX native filename was accepted");}catch(IOException expected){}
    }
}
