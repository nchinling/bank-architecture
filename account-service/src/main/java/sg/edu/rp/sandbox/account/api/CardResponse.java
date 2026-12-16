package sg.edu.rp.sandbox.account.api;

import sg.edu.rp.sandbox.account.domain.IssuedCard;

import java.math.BigDecimal;

/**
 * Public view of an issued credit card.
 * The {@code cardRef} is always returned masked (Req 5.4): at most the last 4 characters
 * are shown and every preceding character is replaced with a fixed masking character,
 * preserving the original length. Masking lives in {@link #from(IssuedCard)} so every code
 * path that returns a card is masked uniformly.
 */
public record CardResponse(
        String cardRef,
        String productCode,
        String rewardType,
        BigDecimal creditLimit,
        String status) {

    private static final char MASK_CHAR = '*';

    public static CardResponse from(IssuedCard c) {
        return new CardResponse(
                mask(c.getCardRef()),
                c.getProductCode(),
                c.getRewardType(),
                c.getCreditLimit(),
                c.getStatus());
    }

    /**
     * Masks a card reference: keeps the last {@code min(4, length)} characters unchanged and
     * replaces every preceding character with {@link #MASK_CHAR}, preserving the original length.
     * E.g. {@code CARD-...wxyz} becomes {@code ************wxyz}.
     */
    private static String mask(String cardRef) {
        if (cardRef == null) {
            return null;
        }
        int length = cardRef.length();
        int visible = Math.min(4, length);
        int masked = length - visible;
        StringBuilder sb = new StringBuilder(length);
        for (int i = 0; i < masked; i++) {
            sb.append(MASK_CHAR);
        }
        sb.append(cardRef, masked, length);
        return sb.toString();
    }
}
