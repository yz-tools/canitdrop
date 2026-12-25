import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.spi.ToolProvider;

/**
 * Makes canitdrop.jar: the tool and its database driver together in one file.
 * Start it with make-one-file.bat, or type: java MakeOneFile.java
 */
public class MakeOneFile {

    private static final Path ONE_FILE = Path.of("canitdrop.jar");
    private static final Path DRIVER = Path.of("lib", "mariadb-java-client-3.5.11.jar");

    public static void main(String[] args) throws IOException {
        Path classes = Files.createTempDirectory("one-file");
        try {
            compile("17", findFiles(Path.of("src"), "*.java"), classes);
            // Start also has to run on old Java, to say that it is too old.
            compile("8", List.of(Path.of("src", "Start.java")), classes);
            pack(classes);
        } finally {
            for (Path file : findFiles(classes, "*")) {
                Files.delete(file);
            }
            Files.delete(classes);
        }
        System.out.println("Made " + ONE_FILE.toAbsolutePath());
    }

    /** Compiles the files, so they run on this version of Java and on newer ones. */
    private static void compile(String java, List<Path> files, Path classes) {
        List<String> arguments = new ArrayList<>(List.of("--release", java, "-Xlint:-options",
                "-classpath", classes.toString(), "-d", classes.toString()));
        files.forEach(file -> arguments.add(file.toString()));
        ToolProvider javac = ToolProvider.findFirst("javac").orElseThrow();
        if (javac.run(System.out, System.err, arguments.toArray(new String[0])) != 0) {
            throw new IllegalStateException("The code did not compile. The errors are above.");
        }
    }

    private static void pack(Path classes) throws IOException {
        Manifest manifest = new Manifest();
        Attributes about = manifest.getMainAttributes();
        about.put(Attributes.Name.MANIFEST_VERSION, "1.0");
        about.put(Attributes.Name.MAIN_CLASS, "Start");
        about.put(Attributes.Name.MULTI_RELEASE, "true"); // the driver has a separate part for Java 11 and newer

        try (JarOutputStream oneFile = new JarOutputStream(Files.newOutputStream(ONE_FILE), manifest);
             JarFile driver = new JarFile(DRIVER.toFile())) {
            for (JarEntry entry : Collections.list(driver.entries())) {
                // Two files only describe the driver's own .jar file, so they do not fit here.
                boolean fits = !entry.getName().equals(JarFile.MANIFEST_NAME)
                        && !entry.getName().endsWith("module-info.class");
                if (fits && !entry.isDirectory()) {
                    add(oneFile, entry.getName(), driver.getInputStream(entry).readAllBytes());
                }
            }
            for (Path file : findFiles(classes, "*.class")) {
                add(oneFile, file.getFileName().toString(), Files.readAllBytes(file));
            }
            // Every copy must come with the license texts: first the one of the tool, then the ones of the driver.
            add(oneFile, "LICENSE", Files.readAllBytes(Path.of("LICENSE")));
            for (Path file : findFiles(Path.of("licenses"), "*.txt")) {
                add(oneFile, "licenses/" + file.getFileName(), Files.readAllBytes(file));
            }
        }
    }

    private static void add(JarOutputStream oneFile, String name, byte[] content) throws IOException {
        oneFile.putNextEntry(new JarEntry(name));
        oneFile.write(content);
        oneFile.closeEntry();
    }

    private static List<Path> findFiles(Path folder, String pattern) throws IOException {
        List<Path> files = new ArrayList<>();
        try (DirectoryStream<Path> found = Files.newDirectoryStream(folder, pattern)) {
            found.forEach(files::add);
        }
        Collections.sort(files);
        return files;
    }
}
