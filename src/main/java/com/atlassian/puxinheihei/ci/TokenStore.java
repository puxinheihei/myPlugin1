package com.atlassian.puxinheihei.ci;

import java.io.IOException;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import javax.crypto.Cipher;
import javax.crypto.spec.*;
import static java.nio.charset.StandardCharsets.UTF_8;

final class TokenStore {
    private static final SecureRandom RANDOM = new SecureRandom();

    static synchronized String transform(Path state, String base, String user, String value, boolean encrypt)
            throws IOException {
        Path keyFile = state.resolveSibling("myplugin-ci.key");
        if (encrypt && Files.notExists(keyFile)) {
            byte[] key = new byte[32];
            RANDOM.nextBytes(key);
            Files.write(keyFile,key,StandardOpenOption.CREATE_NEW);
        }
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            byte[] input = encrypt ? value.getBytes(UTF_8) : Base64.getDecoder().decode(value);
            byte[] iv = new byte[12];
            if (encrypt) RANDOM.nextBytes(iv);
            else {
                if (input.length<28) throw new IOException("Invalid encrypted token");
                System.arraycopy(input,0,iv,0,iv.length);
            }
            cipher.init(encrypt ? Cipher.ENCRYPT_MODE : Cipher.DECRYPT_MODE,
                new SecretKeySpec(Files.readAllBytes(keyFile),"AES"),new GCMParameterSpec(128,iv));
            cipher.updateAAD((base+"\n"+user).getBytes(UTF_8));
            if (!encrypt) return new String(cipher.doFinal(input,12,input.length-12),UTF_8);
            byte[] payload = cipher.doFinal(input);
            byte[] result = Arrays.copyOf(iv,12+payload.length);
            System.arraycopy(payload,0,result,12,payload.length);
            return Base64.getEncoder().encodeToString(result);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IOException("Jenkins token encryption failed",e);
        }
    }
}
