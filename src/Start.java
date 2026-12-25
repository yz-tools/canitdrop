import java.awt.GraphicsEnvironment;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.io.Console;
import java.io.File;
import javax.swing.JOptionPane;
import javax.swing.UIManager;

/**
 * Starts the tool. First it looks if the tool can work here, and if not, it says why in plain words.
 * This file also has to run on old Java, to say that it is too old. So it uses nothing newer than Java 8.
 */
public class Start {

    private static final int OLDEST_JAVA = 17;

    public static void main(String[] args) {
        // Java 8 calls itself 1.8. Later versions have a normal number, such as 17.
        int java = Integer.parseInt(System.getProperty("java.specification.version").replaceFirst("^1\\.", ""));
        if (java < OLDEST_JAVA) {
            stop("This tool needs Java " + OLDEST_JAVA + " or newer. This is Java " + java + ":\n"
                    + System.getProperty("java.home") + "\n\n"
                    + "You can get a newer Java for free, for example at https://adoptium.net\n"
                    + "After that, open a new terminal window and try again.", null);
        }

        // Without this, Java 22 to 24 say that there is a terminal window, even if there is none.
        System.setProperty("jdk.console", "java.base");
        Console console = System.console();
        if (console == null) {
            stop("This tool needs a terminal window, so your password stays hidden.\n"
                    + "On Windows: press the Windows key, type powershell and press Enter.\n"
                    + "On Mac and Linux: open Terminal.", startLine());
        }
        Main.run(console);
    }

    /** The line that starts the one file in a terminal window. Returns null if the tool was not started from it. */
    private static String startLine() {
        String file = System.getProperty("java.class.path");
        boolean isOneFile = file.endsWith(".jar") && !file.contains(File.pathSeparator);
        return isOneFile ? "java -jar \"" + new File(file).getAbsolutePath() + "\"" : null;
    }

    /** Says why the tool cannot start, and what to type (if there is something to type). */
    private static void stop(String text, String line) {
        if (line != null) {
            text += "\n\nThen type or paste this line there:\n" + line;
        }
        System.out.println(text);
        // After a double-click on Windows nobody can see that text, and printing it fails. Then show a small window.
        if (System.out.checkError()) {
            SmallWindow.show(text, line);
        }
        System.exit(1);
    }

    /** This part is separate, because some versions of Java have no windows. The rest has to work there too. */
    private static class SmallWindow {

        static void show(String text, String line) {
            if (GraphicsEnvironment.isHeadless()) {
                return;
            }
            System.setProperty("swing.defaultlaf", UIManager.getSystemLookAndFeelClassName()); // looks like Windows
            Object[] buttons = line == null ? new Object[] {"Close"} : new Object[] {"Copy the line", "Close"};
            int chosen = JOptionPane.showOptionDialog(null, text, "Can It Drop?",
                    JOptionPane.DEFAULT_OPTION, JOptionPane.INFORMATION_MESSAGE, null, buttons, buttons[0]);
            if (line != null && chosen == 0) {
                Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(line), null);
            }
        }
    }
}
