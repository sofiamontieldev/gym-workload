import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.KeyFactory;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;

public class IssueDevServiceJwt {

    public static void main(String[] args) throws Exception {
        Path directory = Path.of(System.getenv("LOCALAPPDATA"), "GymWorkload", "dev-jwt");
        Files.createDirectories(directory);
        Path privateKeyFile = directory.resolve("private.pk8");
        Path publicKeyFile = directory.resolve("public.pem");

        if (Files.notExists(privateKeyFile)) {
            if (Files.exists(publicKeyFile)) {
                throw new IllegalStateException("The local signing key is missing. Restore the matching private key.");
            }
            var generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            Files.write(privateKeyFile, generator.generateKeyPair().getPrivate().getEncoded(),
                    StandardOpenOption.CREATE_NEW);
        }

        var keyFactory = KeyFactory.getInstance("RSA");
        var privateKey = (RSAPrivateCrtKey) keyFactory.generatePrivate(
                new PKCS8EncodedKeySpec(Files.readAllBytes(privateKeyFile)));
        var publicKey = keyFactory.generatePublic(new RSAPublicKeySpec(
                privateKey.getModulus(), privateKey.getPublicExponent()));
        String publicPem = "-----BEGIN PUBLIC KEY-----\n"
                + Base64.getMimeEncoder(64, new byte[] {'\n'}).encodeToString(publicKey.getEncoded())
                + "\n-----END PUBLIC KEY-----\n";
        if (Files.notExists(publicKeyFile)) {
            Files.writeString(publicKeyFile, publicPem, StandardOpenOption.CREATE_NEW);
        } else if (!publicPem.equals(Files.readString(publicKeyFile))) {
            throw new IllegalStateException("The local signing key does not match public.pem.");
        }

        var encoder = Base64.getUrlEncoder().withoutPadding();
        long issuedAt = Instant.now().getEpochSecond();
        String header = """
                {"alg":"RS256","typ":"JWT"}""";
        String claims = """
                {"iss":"gym-crm","sub":"gym-crm","aud":"gym-workload","scope":"workload.read","iat":%d,"exp":%d,"jti":"%s"}"""
                .formatted(issuedAt, issuedAt + 1800, UUID.randomUUID());
        String signedContent = encoder.encodeToString(header.getBytes(StandardCharsets.UTF_8))
                + "." + encoder.encodeToString(claims.getBytes(StandardCharsets.UTF_8));
        var signature = Signature.getInstance("SHA256withRSA");
        signature.initSign(privateKey);
        signature.update(signedContent.getBytes(StandardCharsets.US_ASCII));
        System.out.println(signedContent + "." + encoder.encodeToString(signature.sign()));
    }
}
