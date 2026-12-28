package com.kharmine.admin.web.support;

import static org.assertj.core.api.Assertions.assertThat;

import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.decoder.Decoder;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class QrCodeTest {

    @Test
    void theDrawnPathReadsBackAsTheSameText() throws Exception {
        String text = "otpauth://totp/Kharmine%3A%EC%9A%B4%EC%98%81?secret=MZXW6YTBOI&issuer=Kharmine";
        QrCode qr = QrCode.of(text);
        BitMatrix full = new BitMatrix(qr.size());
        Matcher cell = Pattern.compile("M(\\d+) (\\d+)h1v1h-1z").matcher(qr.path());
        while (cell.find()) {
            full.set(Integer.parseInt(cell.group(1)), Integer.parseInt(cell.group(2)));
        }
        // 둘레의 빈 칸을 떼고 읽는다.
        int[] box = full.getEnclosingRectangle();
        assertThat(box[0]).as("quiet zone").isGreaterThanOrEqualTo(4);
        BitMatrix code = new BitMatrix(box[2]);
        for (int y = 0; y < box[3]; y++) {
            for (int x = 0; x < box[2]; x++) {
                if (full.get(box[0] + x, box[1] + y)) {
                    code.set(x, y);
                }
            }
        }
        assertThat(new Decoder().decode(code).getText()).isEqualTo(text);
    }
}
