import java.security.GeneralSecurityException;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.security.spec.NamedParameterSpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/**
 * Finds out if someone can log in with an empty password. For most login methods that is easy: then nothing is saved.
 * But ed25519 and parsec, two newer methods of MariaDB, also scramble an empty password. It looks like any other then.
 */
public class EmptyPassword {

    public enum Answer { YES, NO, CANNOT_TELL }

    // This is how ed25519 scrambles an empty password. The result is always the same.
    private static final String EMPTY_ED25519 = "4LH+dBF+G5W2CKTyId8xR3SyDqZoQjUNUVNxx8aWbG4";

    // parsec saves how often it scrambled (0 is 1024 times, 1 is 2048 times, 2 is 4096 times...), some random letters
    // that it mixed in, and the result. More than 9 would take too long to try here.
    private static final Pattern PARSEC = Pattern.compile("P([0-9]):([A-Za-z0-9+/]{24}):([A-Za-z0-9+/]{43})");

    /** "saved" is the scrambled password, as the database keeps it. */
    static Answer check(String loginMethod, String saved) {
        return switch (loginMethod) {
            // If nothing at all is saved for these two, the account is not finished. Then nobody can log in to it.
            case "ed25519" -> saved.equals(EMPTY_ED25519) ? Answer.YES : Answer.NO;
            case "parsec" -> saved.isEmpty() ? Answer.NO : tryParsec(saved);
            default -> saved.isEmpty() ? Answer.YES : Answer.NO;
        };
    }

    /** Scrambles an empty password in the same way as the database did, and looks if the result is the same. */
    private static Answer tryParsec(String saved) {
        Matcher parts = PARSEC.matcher(saved);
        if (!parts.matches()) {
            return Answer.CANNOT_TELL;
        }
        int times = 1024 << Integer.parseInt(parts.group(1));
        byte[] mixedIn = Base64.getDecoder().decode(parts.group(2));
        try {
            byte[] scrambled = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA512")
                    .generateSecret(new PBEKeySpec(new char[0], mixedIn, times, 256)).getEncoded();
            String result = Base64.getEncoder().withoutPadding().encodeToString(makePublicKey(scrambled));
            return result.equals(parts.group(3)) ? Answer.YES : Answer.NO;
        } catch (GeneralSecurityException e) {
            return Answer.CANNOT_TELL; // some small versions of Java leave these parts out
        }
    }

    /** Java makes a key from random numbers. Here it gets the scrambled password instead, just like in the database. */
    private static byte[] makePublicKey(byte[] scrambled) throws GeneralSecurityException {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("Ed25519");
        generator.initialize(NamedParameterSpec.ED25519, new SecureRandom() {
            @Override
            public void nextBytes(byte[] numbers) {
                System.arraycopy(scrambled, 0, numbers, 0, numbers.length);
            }
        });
        byte[] key = generator.generateKeyPair().getPublic().getEncoded();
        return Arrays.copyOfRange(key, key.length - 32, key.length); // the part in front only says what it is
    }
}
