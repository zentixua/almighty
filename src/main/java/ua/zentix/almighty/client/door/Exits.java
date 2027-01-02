package ua.zentix.almighty.client.door;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * Which calls into code that no loader rewrites (the JDK and the libraries under the game) a held thread may make.
 * What is not listed as inert is a way out, so a library or a JDK class nobody thought of is closed, not open.
 */
final class Exits {
    private Exits() {}

    /** Is this class (internal name) out of the loader's reach? Set by the loader's part before the first class comes. */
    static volatile Predicate<String> library = owner -> owner.startsWith("java/");

    private static final Pattern INERT = Pattern.compile(String.join("|",
            "java/lang/(?!Process|ClassLoader|ModuleLayer|Compiler)[^/]+",
            "java/lang/(ref|constant|runtime|annotation|reflect)/.*",
            "java/lang/invoke/(?!MethodHandleProxies)[^/]+",
            "java/(math|time|text)/.*",
            "java/util/(?!prefs/|logging/|spi/|Timer)[^/]+",
            "java/util/(function|stream|regex|random|concurrent|zip)/.*",
            "java/util/jar/(Manifest|Attributes.*|JarEntry|JarInputStream)",
            "java/io/(?!Object(In|Out)putStream|FileDescriptor).*",
            "java/nio/(charset/.*|[^/]+)", "java/nio/file/[^/]+", "java/nio/file/attribute/.*",
            "java/nio/channels/(Channels|Channel|(Readable|Writable|Seekable)?ByteChannel|FileChannel(\\$.*)?)",
            "java/net/(IDN|URI|URL|URLEncoder|URLDecoder|InetAddress|Inet[46]Address|InetSocketAddress|SocketAddress|[A-Za-z]+Exception)",
            "java/security/(MessageDigest|SecureRandom|[A-Za-z]*Key[A-Za-z]*(?<!Store)|Signature|[A-Za-z]+Exception|spec/.*)",
            "javax/(crypto|annotation)/.*",
            "java/awt/(geom/.*|Color|image/.*|Rectangle|Point|Dimension)",
            "sun/misc/Unsafe", "java/security/AccessController", "jdk/jfr/(Event.*|[A-Za-z]*Control|Category|Label|Name)",
            // Libraries the launcher or a loader brings. What their own code does with files was walked through once, class by class.
            "com/google/gson/.*",
            "com/google/common/(base|collect|cache|primitives|math|hash|graph|escape|io|util/concurrent)/.*",
            "com/google/common/reflect/Type.*", "com/google/common/net/(HostAndPort|InetAddresses|InternetDomainName)",
            "com/mojang/(brigadier|serialization|datafixers|logging(?!/plugins)|math|text2speech|jtracy)/.*",
            "com/mojang/authlib/(GameProfile|SignatureState|properties/.*|minecraft/(MinecraftProfileTexture.*|UserApiService\\$User.*))",
            "it/unimi/dsi/fastutil/(?!io/(Bin|Text|Inspectable)).*", "org/joml/.*", "org/slf4j/.*",
            "org/apache/logging/log4j/((message|spi)/.*|[^/]+)",
            "org/apache/commons/lang3/(?!reflect/|concurrent/|Serialization|ThreadUtils).*",
            "org/apache/commons/codec/(?!cli/).*",
            "org/apache/commons/io/(IOUtils|FilenameUtils|Charsets|EndianUtils|input/(BOM|Bounded|Tee|Counting|Null|CloseShield|CharSequence)[A-Za-z]*"
                    + "|output/(ByteArray|StringBuilder|Null|Tee|Counting|CloseShield)[A-Za-z]*)",
            "io/netty/(buffer|util|channel(?!/(epoll|kqueue|unix|socket/|DefaultFileRegion|local))|handler/(codec|flow|flush|timeout|logging))/.*",
            "io/netty/channel/socket/(Socket|Server|Duplex)[A-Za-z]*",
            "com/ibm/icu/(text|util|lang|math|number)/.*", "com/jcraft/(?!jorbis/VorbisFile).*",
            "org/lwjgl/(?!.*(TinyFile|/nfd/|/libc/|/linux/|/windows/|/macosx/|SharedLibrary|/JNI|/Library"
                    + "|/SDL(Clipboard|Misc|Process|IOStream|Filesystem|Storage|AsyncIO|Dialog|SharedObject|LoadSO|Camera|Tray))).*",
            "net/neoforged/bus/.*", "net/neoforged/api/.*",
            "net/neoforged/neoforgespi/(language|locating)/.*",
            "net/neoforged/fml/(ModWorkManager|DeferredWorkQueue|ModLoader|ModList|ModContainer|ModLoadingContext|InterModComms|LogicalSide|event/.*"
                    + "|i18n/.*|loading/(FMLPaths|FMLEnvironment|FMLLoader)|config/.*|common/[^/]+)(\\$.*)?",
            // A mod's own jar: from 26.1 on NeoForge's packs read the files of mods, and its own, through it.
            "net/neoforged/fml/jarcontents/Jar(Contents|Resource)",
            "com/electronwill/nightconfig/core/(?!conversion/).*",
            "net/fabricmc/(api|loader/api)/.*", "net/fabricmc/loader/impl/game/minecraft/Hooks",
            "org/spongepowered/asm/(mixin/injection/(callback|invoke/arg)|synthetic)/.*", "com/llamalad7/mixinextras/.*",
            "kotlin/(?!io/|system/|concurrent/|script).*", "org/jetbrains/annotations/.*", "org/jspecify/.*", "org/apache/maven/artifact/versioning/.*"));

    /** A way out inside an inert class: a pattern of "owner.name(descriptor)" and what kind it is. */
    private record Out(Pattern call, String kind) {
        Out(String call, String kind) {
            this(Pattern.compile("(?:" + call + ")\\(.*"), kind);
        }
    }

    private static final Pattern NAMES = Pattern.compile("java/lang/reflect/Field\\.(getName|getType|getModifiers|getAnnotation.*|getDeclar.*|getGeneric.*)\\(.*");

    /** The first match counts. */
    private static final List<Out> OUT = List.of(
            new Out("java/lang/Runtime\\.(?!availableProcessors|(max|total|free)Memory|gc|version|getRuntime)\\w+", "process"),
            new Out("java/lang/System\\.(exit|load.*|getenv|setPropert.*|clearProperty|setOut|setErr|setIn|console|setSecurityManager)", "system"),
            new Out("java/lang/Thread\\.start", "start"),
            new Out("java/lang/Thread\\.(ofVirtual|ofPlatform|startVirtualThread|setDefaultUncaughtExceptionHandler)|java/lang/Thread\\$Builder.*", "thread"),
            new Out("java/lang/reflect/(Method\\.invoke|Constructor\\.newInstance|Field\\.(set|get).*)|java/lang/Class\\.newInstance", "reflect"),
            new Out("java/lang/(Module|invoke/MethodHandles\\$Lookup)\\.(add|define|find|unreflect|ensure).*"
                    + "|java/lang/invoke/MethodHandles\\.privateLookupIn", "code"),
            // What it leads to nobody sees: what it is given decides.
            new Out("java/lang/invoke/MethodHandle\\.invoke.*", "handle"),
            new Out("java/io/(FileInputStream|FileReader)\\.<init>|java/io/File\\.(exists|is(File|Directory|Hidden)|length|list.*|lastModified|can.*|getCanonical.*)"
                    + "|java/util/zip/ZipFile\\.<init>|java/nio/file/Path\\.toRealPath", "read"),
            new Out("java/nio/file/Files\\.(newInputStream|newBufferedReader|newByteChannel|read.*|lines|list|walk.*|find|newDirectoryStream|exists|notExists|is.*|size"
                    + "|getLastModifiedTime|getAttribute|getFileAttributeView|probeContentType|mismatch)|java/nio/channels/FileChannel\\.open", "read"),
            new Out("java/nio/file/Files\\.\\S*|java/io/(FileOutputStream|FileWriter|RandomAccessFile)\\.<init>|java/io/File\\.(create|delete|mkdir|rename|set).*"
                    + "|java/nio/file/(Path|WatchService|FileSystem)\\.(register|newWatchService)|java/nio/file/FileSystems\\.newFileSystem"
                    + "|java/nio/channels/FileChannel\\.(?!read|size|position|close|isOpen)\\w+", "write"),
            new Out("java/net/URL\\.(open.*|getContent)|java/net/InetAddress\\.(getByName|getAllByName|getLocalHost|isReachable|getHostName|getCanonicalHostName)"
                    + "|java/net/InetSocketAddress\\.(<init>|getHostName)", "network"),
            new Out("io/netty/(channel|bootstrap)/.*\\.(connect|bind|register|deregister|write|writeAndFlush)", "network"),
            new Out("io/netty/(util/internal/(?!ThreadLocalRandom|StringUtil|ObjectUtil|TypeParameterMatcher)|channel/unix/|buffer/\\w*Unsafe).*", "native"),
            // Its second shape takes a raw address.
            new Out("org/joml/.*Address", "native"),
            new Out("org/lwjgl/glfw/GLFW\\.n?glfw[SG]etClipboardString", "clipboard"),
            new Out("org/lwjgl/openal/ALC11\\.n?alcCapture.*|org/lwjgl/sdl/SDLAudio\\.n?SDL_Open.*", "microphone"),
            new Out("org/lwjgl/stb/STBImageWrite\\.n?stbi_write_(?!.*to_func).*|org/lwjgl/.*\\.(.*_filename|.*_from_file|n?FT_New_Face|n?FT_Open_Face|n?stbi_load|n?stbi_info)"
                    + "|org/lwjgl/system/(Configuration|FunctionProvider|APIUtil).*|org/lwjgl/(openal/ALC|opengl/GL)\\.create", "native"),
            new Out("com/google/common/io/(File|MoreFiles|Resources).*|com/google/common/util/concurrent/(SimpleTimeLimiter.*|ServiceManager.*|MoreExecutors\\.(add|getExiting).*)", "file"),
            new Out("org/apache/commons/lang3/SystemUtils\\.get.*", "file"),
            // They read and write the private fields of any object they are given.
            new Out("org/apache/commons/lang3/builder/(Reflection.*|\\w+\\.reflection\\w+)", "reflection"),
            new Out("com/google/gson/(Gson\\.(toJson|toJsonTree)|TypeAdapter\\.(toJson|toJsonTree|write))", "serialize"),
            new Out("net/neoforged/fml/(config/.*\\.(save|load|open|sync|unload|accept|register).*|(ModContainer|ModLoadingContext)\\.registerConfig"
                    + "|loading/FMLPaths\\.(getOrCreate|setup|load).*|loading/FMLLoader\\.(begin|complete|onInitial|setup|launch).*)", "write"),
            // Reading in it stays in it. To make one of some file or folder, or to ask where it lies, is no reading of a pack.
            new Out("net/neoforged/fml/jarcontents/(JarContents\\.(?!(get|containsFile|openFile|readFile|visitContent)\\()|JarResource\\.(?!(open|bufferedReader|readAllBytes|retain)\\())\\w+", "file"),
            new Out("java/nio/file/(SecureDirectoryStream\\.(delete|move|new).*|attribute/.*View\\.set.*)", "write"),
            new Out("com/electronwill/nightconfig/core/Config\\.setInsertion.*", "system"),
            new Out("com/electronwill/nightconfig/core/(file|io/(Writing|Parsing)Mode).*", "write"));

    private static final Pattern PLACES = Pattern.compile("Ljava/(io/File|nio/file/(Path|File)[A-Za-z]*|net/UR(L|I|LConnection|LClassLoader));");
    /** JDK constructors where a text is a file's name, or that open the file they are given. */
    private static final Pattern NAMED = Pattern.compile("java/(io/(PrintStream|PrintWriter)|util/Formatter)\\.<init>\\(Ljava/lang/String;.*"
            + "|java/(io/(PrintStream|PrintWriter|InputStreamReader|OutputStreamWriter)|util/(Formatter|Scanner))\\.<init>\\(Ljava/(io/File|nio/file/Path);.*");
    private static final Pattern RAW = Pattern.compile("io/netty/buffer/\\w+\\.\\w+\\(J.*");
    /** Calls that hand an argument to another thread. */
    private static final Pattern HAND = Pattern.compile("(java/util/concurrent|com/google/common/util/concurrent|io/netty/(util/concurrent|channel))/.*");
    private static final Pattern NET = Pattern.compile("(java|javax)/net/.*|java/nio/channels/.*|io/netty/(bootstrap|resolver)/.*|com/mojang/authlib/.*|org/apache/(http|hc)/.*|okhttp3/.*");
    /** Libraries that write files, by name or as an archive or a picture. */
    private static final Pattern FILES = Pattern.compile("org/apache/commons/(io|compress)/.*|javax/imageio/.*|java/util/(prefs|logging|jar)/.*|okio/.*|net/lingala/.*");
    /** The last one opens a link or a file with the computer's own program for it: so the game does from 26.3 on. */
    private static final Pattern PROCESS = Pattern.compile("java/lang/Process.*|java/awt/Desktop|org/lwjgl/sdl/SDLMisc");

    private static final Map<String, String> KINDS = new ConcurrentHashMap<>();
    private static final Map<String, Boolean> INERTS = new ConcurrentHashMap<>();

    /** Is anything of this library class open at all? */
    static boolean inert(String owner) {
        return INERTS.computeIfAbsent(owner, o -> INERT.matcher(o).matches());
    }

    /** What kind of way out a call into a library is, or null for an inert one. */
    static String kind(String owner, String name, String descriptor) {
        String kind = KINDS.computeIfAbsent(owner + "." + name + descriptor, call -> {
            String found = find(owner, call, descriptor);
            return found == null ? "" : found;
        });
        return kind.isEmpty() ? null : kind;
    }

    private static String find(String owner, String call, String descriptor) {
        if (owner.startsWith("[")) return null;
        if (!inert(owner)) {
            return NET.matcher(owner).matches() ? "network" : FILES.matcher(owner).matches() ? "file" : PROCESS.matcher(owner).matches() ? "process"
                    : owner.equals("org/lwjgl/sdl/SDLClipboard") ? "clipboard" // the game's own from 26.3 on
                    : owner.startsWith("com/sun/jna/") || owner.startsWith("org/lwjgl/") ? "native" : "closed";
        }
        if (NAMES.matcher(call).matches()) return null;
        for (Out out : OUT) if (out.call.matcher(call).matches()) return out.kind;
        if (NAMED.matcher(call).matches()) return "write";
        if (RAW.matcher(call).matches()) return "native";
        boolean known = owner.startsWith("java/") || owner.startsWith("net/neoforged/") || owner.startsWith("net/fabricmc/");
        return !known && PLACES.matcher(descriptor.substring(0, descriptor.indexOf(')') + 1)).find() ? "file" : null;
    }

    static boolean hands(String owner) {
        return HAND.matcher(owner).matches();
    }
}
