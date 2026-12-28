package com.brunoSantos.wallet_app.wallet.domain;

import com.brunoSantos.wallet_app.shared.exception.InvalidParameterException;

import java.util.regex.Pattern;

public final class WalletName {
    public static final int MAX_LENGTH = 255;
    public static final String REQUIRED = "Nome é obrigatório.";
    public static final String TOO_LONG = "Nome deve ter até 255 caracteres.";
    public static final String INVALID_CHARACTER = "Nome contém caractere inválido.";
    public static final String WITHOUT_NUL = "[^\\x00]*";
    public static final String DESCRIPTION =
            "De 1 a 255 caracteres após remover espaços Unicode das pontas; a grafia restante é preservada.";

    // Unicode White_Space; keep the same set in the V8 index expression.
    private static final String WHITE_SPACE = "\\u0009-\\u000D\\u0020\\u0085\\u00A0\\u1680"
            + "\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000";
    // JSON Schema searches for a match; require a nonblank name and the true end of input.
    public static final String INPUT_PATTERN =
            "^[" + WHITE_SPACE + "]*[^\\x00" + WHITE_SPACE + "][^\\x00]*(?![\\s\\S])";

    private static final Pattern EDGE_SPACES = Pattern.compile(
            "\\A[" + WHITE_SPACE + "]++|(?<![" + WHITE_SPACE + "])[" + WHITE_SPACE + "]++\\z");

    private WalletName() {}

    public static String normalize(String name) {
        return name == null ? null : EDGE_SPACES.matcher(name).replaceAll("");
    }

    public static String requireValid(String name) {
        String normalized = normalize(name);
        if (normalized == null || normalized.isEmpty()) throw new InvalidParameterException("name", REQUIRED);
        if (normalized.codePointCount(0, normalized.length()) > MAX_LENGTH) {
            throw new InvalidParameterException("name", TOO_LONG);
        }
        if (normalized.indexOf('\0') >= 0) throw new InvalidParameterException("name", INVALID_CHARACTER);
        return normalized;
    }
}
