package ro.reflex.uvstudio;

import android.app.AlertDialog;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.security.MessageDigest;

/** Native Android port of RxJa Tools' Japanese-data upload view. */
final class RxJaDataScreen extends ToolScreen {
    private byte[] image;
    private String fileName = "";
    private TextView fileInfo;

    RxJaDataScreen(MainActivity app, RadioLink link) {
        super(app, link, "RxJa Japanese data",
                "Install or repair ja_res.bin without reflashing the firmware. Uses RxJa UART commands 0x0744/0x0746 and SPI region 0x122000–0x14BFFF.");
    }

    @Override protected void build() {
        LinearLayout card = plain();
        fileInfo = Ui.body(app, "No ja_res.bin selected.");
        card.addView(fileInfo);
        LinearLayout row = Ui.row(app);
        row.setPadding(0, dp(10), 0, 0);
        card.addView(row);
        rowButton(row, "Choose ja_res.bin", 0, v -> choose());
        rowButton(row, "Write + verify", 1, v -> confirmWrite());
        note("Compatible resource format: JF03, version 3. The app writes the body first and the JF03 identifier last, so an interrupted transfer is ignored by RxJa. Every byte is then read back and compared. Do not disconnect the cable during transfer.");
        note("This operation requires the radio to be running RxJa firmware in normal mode. It does not run in DFU mode.");
        button("Cancel", 3, v -> { cancel(); setStatus("Cancelling at the next chunk…", Ui.WARN); });
    }

    private void choose() {
        app.pickFile("application/octet-stream", new String[]{"application/octet-stream", "application/binary", "*/*"}, (name, bytes) -> {
            if (bytes == null) return;
            String invalid = validate(bytes);
            if (invalid != null) {
                image = null; fileInfo.setTextColor(Ui.DANGER); fileInfo.setText(invalid); return;
            }
            image = bytes; fileName = name;
            runLocal("ja-hash", progress -> sha256(bytes), (hash, error) -> {
                if (error != null) { image = null; fileInfo.setTextColor(Ui.DANGER); fileInfo.setText(error.getMessage()); return; }
                fileInfo.setTextColor(Ui.MUTED);
                fileInfo.setText(name + "\n" + bytes.length + " bytes · SHA-256 " + hash.substring(0, 16) + "… · JF03 v3");
            });
        });
    }

    private String validate(byte[] b) {
        if (b.length < 8) return "Invalid ja_res.bin: file is too short.";
        if (b[0] != 'J' || b[1] != 'F' || b[2] != '0' || b[3] != '3') return "Invalid ja_res.bin: JF03 identifier not found.";
        if (UvProtocol.u16(b, 6) != Radio.RXJA_JA_VERSION) return "Unsupported Japanese resource format version. This app requires v3.";
        if (b.length > Radio.RXJA_JA_REGION_SIZE) return "ja_res.bin exceeds the RxJa resource region (0x2A000 bytes).";
        return null;
    }

    private void confirmWrite() {
        if (image == null) { app.toast("Select a valid ja_res.bin first."); return; }
        new AlertDialog.Builder(app).setTitle("Write Japanese data?")
                .setMessage("This writes " + image.length + " bytes to the RxJa Japanese-data region at SPI 0x122000. The resource identifier is written last, then the entire image is read back and verified. Continue only with RxJa firmware running.")
                .setNegativeButton("Cancel", null).setPositiveButton("Write", (d, w) -> upload()).show();
    }

    private void upload() {
        final byte[] data = image.clone();
        withRadio("rxja-ja-upload", progress -> {
            progress.publish(1, "Checking RxJa capability…");
            Radio.RxJaInfo info = app.radio.rxjaInfo(1800);
            if (info == null || !info.hasJapaneseData()) throw new Exception("RxJa Japanese-data protocol was not detected. Start a compatible RxJa firmware (not DFU/Fusion) and reconnect.");
            String firmware = app.radio.rxjaJapaneseHello(2000);
            progress.publish(2, "Connected: " + firmware);
            app.radio.uploadRxJaJapaneseData(data, progress);
            return true;
        }, (value, error) -> {
            if (error != null) return;
            finishProgress("Japanese data written and read-back verified. Restart the radio to load the new font and translations.", Ui.OK);
        });
    }

    private static String sha256(byte[] data) throws Exception {
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(data);
        StringBuilder out = new StringBuilder();
        for (byte b : hash) out.append(String.format("%02x", b & 255));
        return out.toString();
    }
}
