package cn.nynu.campusdemo

import java.io.File
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Modifier
import java.net.URL
import java.net.URLClassLoader
import javax.tools.ToolProvider
import org.junit.Assert.*
import org.junit.ClassRule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Execute actual Java and Kotlin bytecode against recording platform stubs.
 * No provider registration, device permissions or installer effects happen in this suite.
 */
class ProviderParityTest {
    companion object {
        @ClassRule @JvmField val harness = ProviderParityHarness()
    }

    @Test fun manifestClassAndPublicJavaAbiMatchIncludingCheckedException() {
        fun surface(type: Class<*>) = type.declaredMethods.filter { Modifier.isPublic(it.modifiers) }
            .map { method -> method.name to (method.parameterTypes.map { it.name } +
                method.returnType.name + method.exceptionTypes.map { it.name }) }.toSet()
        val java = harness.java.type
        val kotlin = harness.kotlin.type
        assertEquals(java.name, kotlin.name)
        assertEquals(java.superclass.name, kotlin.superclass.name)
        assertTrue(Modifier.isFinal(kotlin.modifiers))
        assertEquals(java.getConstructor().parameterTypes.size, kotlin.getConstructor().parameterTypes.size)
        assertEquals(surface(java), surface(kotlin))
        assertEquals(true, harness.invoke(harness.kotlin, "onCreate"))
    }

    @Test fun legalCameraAndVerifiedFilePathModeAndProviderMimeStayEquivalent() {
        for (route in listOf("/shot.jpg", "/verified.apk", "/verified-123456789012.apk")) {
            for (mode in listOf("r", "w", "rw", "rt", "")) {
                val old = harness.open(harness.java, route, mode)
                val new = harness.open(harness.kotlin, route, mode)
                assertEquals("$route $mode", old, new)
                if (mode == "r") assertTrue(new.endsWith(":read"))
                else if (mode == "w" && route == "/shot.jpg") assertEquals("shot.jpg:create/write/truncate", new)
                else assertEquals("FileNotFoundException", new)
            }
        }
        assertEquals("image/jpeg", harness.mime(harness.kotlin, "/shot.jpg"))
        assertEquals("application/vnd.android.package-archive", harness.mime(harness.kotlin, "/verified.apk"))
    }

    @Test fun unlistedNamesStayUnavailableAndRequireNoPathAccessForMime() {
        for (route in listOf(null, "/", "/unknown", "/verified-extra.apk", "/verified-1234567890123.apk")) {
            assertEquals("IllegalArgumentException", harness.open(harness.java, route, "r"))
            assertEquals("IllegalArgumentException", harness.open(harness.kotlin, route, "r"))
            assertEquals(harness.mime(harness.java, route), harness.mime(harness.kotlin, route))
        }
    }

    @Test fun exactProjectionOrderMetadataAndUnsupportedMutationsAreUnchanged() {
        for (route in listOf("/shot.jpg", "/verified.apk", "/verified-123456789012.apk")) {
            for (projection in listOf(null, emptyArray(), arrayOf("_size", "unknown", "_display_name", "_size"))) {
                assertEquals(harness.query(harness.java, route, projection), harness.query(harness.kotlin, route, projection))
            }
        }
        assertEquals(listOf("_display_name", "_size") to listOf("verified.apk", 4L),
            harness.query(harness.kotlin, "/shot.jpg", null))
        for (which in listOf(harness.java, harness.kotlin)) {
            for (name in listOf("insert", "update", "delete")) {
                val method = which.type.declaredMethods.single { it.name == name }
                val args = arrayOfNulls<Any>(method.parameterCount).apply { this[0] = which.uri("/shot.jpg") }
                val error = assertThrows(InvocationTargetException::class.java) { method.invoke(which.provider, *args) }
                assertTrue(error.targetException is UnsupportedOperationException)
            }
        }
    }
}

class ProviderParityHarness : TemporaryFolder() {
    class Side(val loader: URLClassLoader, val type: Class<*>, val provider: Any) {
        fun uri(path: String?): Any = loader.loadClass("android.net.Uri").getConstructor(String::class.java)
            .newInstance(path)
    }

    lateinit var java: Side
        private set
    lateinit var kotlin: Side
        private set
    private lateinit var cache: File

    override fun before() {
        super.before()
        cache = newFolder()
        File(cache, "shot.jpg").writeText("mock")
        File(cache, "update").mkdir()
        File(cache, "update/verified.apk").writeText("not an installable file")
        File(cache, "update/verified-123456789012.apk").writeText("synthetic")
        val scratch = newFolder()
        val files = stubs.map { (name, source) ->
            File(scratch, "$name.java").apply {
                checkNotNull(parentFile).mkdirs()
                writeText(source)
            }.path
        }
        val reference = "src/testDebug/resources/historical-java/UpdateFileProvider.java"
        val source = listOf(File(reference), File("app", reference)).first(File::isFile)
        val classes = newFolder()
        val compiler = checkNotNull(ToolProvider.getSystemJavaCompiler())
        check(compiler.run(null, null, null, "-proc:none", "-d", classes.path, source.path, *files.toTypedArray()) == 0)

        val stubsAt = classes.toURI().toURL()
        val kotlinAt = checkNotNull(UpdateFileProvider::class.java.protectionDomain?.codeSource?.location)
        java = side(arrayOf(stubsAt))
        kotlin = side(arrayOf(kotlinAt, stubsAt))
    }

    private fun side(urls: Array<URL>): Side {
        val name = "cn.nynu.campusdemo.UpdateFileProvider"
        val host = this::class.java.classLoader
        val loader = object : URLClassLoader(urls, host) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> {
                if (name != "cn.nynu.campusdemo.UpdateFileProvider" && !name.startsWith("android."))
                    return super.loadClass(name, resolve)
                val type = findLoadedClass(name) ?: findClass(name)
                if (resolve) resolveClass(type)
                return type
            }
        }
        val type = loader.loadClass(name)
        check(type.classLoader === loader)
        val instance = type.getConstructor().newInstance()
        type.getMethod("setTestCache", File::class.java).invoke(instance, cache)
        return Side(loader, type, instance)
    }

    override fun after() {
        if (::java.isInitialized) java.loader.close()
        if (::kotlin.isInitialized) kotlin.loader.close()
        super.after()
    }

    fun invoke(side: Side, method: String, vararg args: Any?): Any? =
        side.type.declaredMethods.first { it.name == method }.invoke(side.provider, *args)

    fun mime(side: Side, route: String?) = invoke(side, "getType", side.uri(route))

    fun open(side: Side, route: String?, mode: String): String = try {
        val fd = checkNotNull(invoke(side, "openFile", side.uri(route), mode))
        val file = fd.javaClass.getField("target").get(fd) as File
        val flags = fd.javaClass.getField("mode").getInt(fd)
        val flagNames = when (flags) {
            0x10000000 -> "read"
            0x2c000000 -> "create/write/truncate"
            else -> "other ($flags)"
        }
        file.relativeTo(cache).invariantSeparatorsPath + ":" + flagNames
    } catch (e: InvocationTargetException) { e.targetException.javaClass.simpleName }

    fun query(side: Side, route: String, columns: Array<String>?): Pair<List<*>, List<*>> {
        val cursor = checkNotNull(invoke(side, "query", side.uri(route), columns, null, null, null))
        val projection = cursor.javaClass.getField("columns").get(cursor) as Array<*>
        val values = cursor.javaClass.getField("values").get(cursor) as List<*>
        return projection.toList() to values
    }

    private val stubs = mapOf(
        "android/content/ContentProvider" to """
            package android.content;
            public abstract class ContentProvider {
                Context context;
                public void setTestCache(java.io.File root){context=new Context(root);}
                public Context getContext(){return context;}
                public abstract boolean onCreate();
                public abstract android.os.ParcelFileDescriptor openFile(android.net.Uri u, String mode) throws java.io.FileNotFoundException;
                public abstract String getType(android.net.Uri u);
                public abstract android.database.Cursor query(android.net.Uri u,String[] p,String s,String[] a,String o);
                public abstract android.net.Uri insert(android.net.Uri u,ContentValues v);
                public abstract int update(android.net.Uri u,ContentValues v,String s,String[] a);
                public abstract int delete(android.net.Uri u,String s,String[] a);
            }
        """.trimIndent(),
        "android/content/ContentValues" to "package android.content; public class ContentValues {}",
        "android/content/Context" to """
            package android.content;
            public class Context {
                private final java.io.File cache;
                public Context(java.io.File cache){this.cache=cache;}
                public java.io.File getCacheDir(){return cache;}
            }
        """.trimIndent(),
        "android/net/Uri" to """
            package android.net;
            public class Uri {
                private final String path;
                public Uri(String path){this.path=path;}
                public String getPath(){return path;}
            }
        """.trimIndent(),
        "android/database/Cursor" to "package android.database; public interface Cursor {}",
        "android/database/MatrixCursor" to """
            package android.database;
            public class MatrixCursor implements Cursor {
                public final String[] columns;
                public final java.util.List<Object> values=new java.util.ArrayList<>();
                public MatrixCursor(String[] columns){this.columns=columns;}
                public RowBuilder newRow(){return new RowBuilder();}
                public class RowBuilder {
                    public RowBuilder add(Object value){values.add(value);return this;}
                }
            }
        """.trimIndent(),
        "android/provider/OpenableColumns" to """
            package android.provider;
            public interface OpenableColumns { String DISPLAY_NAME="_display_name"; String SIZE="_size"; }
        """.trimIndent(),
        "android/os/ParcelFileDescriptor" to """
            package android.os;
            public class ParcelFileDescriptor {
                public static final int MODE_CREATE=0x08000000, MODE_WRITE_ONLY=0x20000000, MODE_TRUNCATE=0x04000000, MODE_READ_ONLY=0x10000000;
                public final java.io.File target;
                public final int mode;
                public ParcelFileDescriptor(java.io.File target,int mode){this.target=target;this.mode=mode;}
                public static ParcelFileDescriptor open(java.io.File f,int flags){return new ParcelFileDescriptor(f,flags);}
            }
        """.trimIndent(),
    )
}
