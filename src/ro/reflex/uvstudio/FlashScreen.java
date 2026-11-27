package ro.reflex.uvstudio;

import android.app.AlertDialog;
import android.hardware.usb.UsbDevice;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;

/**
 * Firmware flashing, natively.
 *
 * Two devices are involved: the bootloader (only in DFU mode, identified by its
 * 0x0518 notices, VID/PID not assumed) and the running firmware
 * (0x36B7:0xFFFF), which comes back after the reboot. The image is programmed
 * 256 bytes at a time; assets are written afterwards when the .bin carries an
 * FWA1 pack.
 */
final class FlashScreen extends ToolScreen {

    private TextView fileLabel;
    private FirmwarePackage pack;
    private byte[] pairedJapaneseData;
    private String selectedRxJaVersion;

    FlashScreen(MainActivity app, RadioLink link) {
        super(app, link, "Flash firmware",
                "The radio must be in bootloader (DFU) mode: hold PTT while powering on, "
                + "then plug the USB-C cable. Do not unplug anything until the end.");
    }

    @Override
    protected void build() {
        LinearLayout card = plain();
        fileLabel = Ui.body(app, "No firmware file selected.");
        card.addView(fileLabel);

        LinearLayout row = Ui.row(app);
        row.setPadding(0, dp(10), 0, 0);
        card.addView(row);
        rowButton(row, "Choose .bin…", 0, v -> choose());
        rowButton(row, "Flash", 1, v -> confirmFlash());

        LinearLayout catalogRow = Ui.row(app);
        catalogRow.setPadding(0, dp(8), 0, 0);
        card.addView(catalogRow);
        rowButton(catalogRow, "Firmware catalog…", 3, v -> openCatalog());

        /* Progress under the buttons, before the explanatory block. */
        addProgressBlock();

        LinearLayout help = plain();
        help.addView(Ui.label(app, "BOOTLOADER MODE"));
        help.addView(Ui.body(app,
                "1. Unplug the radio.\n"
                + "2. Hold PTT and switch the radio on — the screen stays dark.\n"
                + "3. Plug the USB-C cable.\n"
                + "4. Tap Flash. Android may ask for USB permission once more.\n\n"
                + "The image is written page by page (256 bytes). When the bootloader is "
                + "done it restarts by itself; the app then waits up to two minutes for the "
                + "running firmware and writes the assets if the package has them."));
    }

    private void choose() {
        app.pickFile("application/octet-stream", new String[] {"application/octet-stream", "*/*"},
                (name, bytes) -> {
                    if (bytes == null) return;
                    pairedJapaneseData = null;
                    selectedRxJaVersion = null;
                    pack = FirmwarePackage.parse(bytes);
                    if (pack.error != null) {
                        fileLabel.setTextColor(Ui.DANGER);
                        fileLabel.setText(pack.error);
                        return;
                    }
                    fileLabel.setTextColor(Ui.MUTED);
                    fileLabel.setText(name + " · image " + pack.image.length + " bytes"
                            + (pack.assets != null
                            ? " · assets " + pack.assets.length + " bytes (" + pack.buildId() + ")"
                            : " · no asset pack"));
                });
    }

    /* ------------------------------ catalog ------------------------------- */

    private void openCatalog() {
        runLocal("catalog", progress -> {
            List<Catalog.RxJaRelease> rxja = java.util.Collections.emptyList();
            List<Catalog.Entry> upstream = java.util.Collections.emptyList();
            String rxjaError = null, upstreamError = null;
            try { rxja = Catalog.rxjaReleases(); } catch (Exception e) { rxjaError = e.getMessage(); }
            try { upstream = Catalog.firmware(); } catch (Exception e) { upstreamError = e.getMessage(); }
            return new Object[]{rxja, upstream, rxjaError, upstreamError};
        }, (result, error) -> {
            if (error != null) { app.toast("Catalog: " + error.getMessage()); return; }
            @SuppressWarnings("unchecked") List<Catalog.RxJaRelease> rxja = (List<Catalog.RxJaRelease>) result[0];
            @SuppressWarnings("unchecked") List<Catalog.Entry> upstream = (List<Catalog.Entry>) result[1];
            if (rxja.isEmpty() && upstream.isEmpty()) {
                app.toast("No firmware in the catalog. " + String.valueOf(result[2]) + " " + String.valueOf(result[3])); return;
            }
            String[] labels = new String[rxja.size() + upstream.size()];
            for (int i=0; i<rxja.size(); i++) labels[i] = rxja.get(i).label();
            for (int i=0; i<upstream.size(); i++) labels[rxja.size()+i] = upstream.get(i).label();
            new AlertDialog.Builder(app).setTitle("Firmware catalog")
                    .setItems(labels, (dialog, which) -> {
                        if (which < rxja.size()) downloadRxJa(rxja.get(which));
                        else downloadFirmware(upstream.get(which-rxja.size()));
                    }).show();
        });
    }

    private void downloadRxJa(Catalog.RxJaRelease release) {
        runLocal("rxja-release-download", progress -> {
            progress.publish(2, "Downloading RxJa v" + release.version + " firmware…");
            byte[] fw = Catalog.download(release.firmwareUrl, progress, 2, 45, release.firmwareSha);
            progress.publish(48, "Downloading matching Japanese data…");
            byte[] ja = Catalog.download(release.jaUrl, progress, 48, 75, release.jaSha);
            if (ja.length < 8 || ja[0] != 'J' || ja[1] != 'F' || ja[2] != '0' || ja[3] != '3'
                    || UvProtocol.u16(ja, 6) != Radio.RXJA_JA_VERSION || ja.length > Radio.RXJA_JA_REGION_SIZE)
                throw new Exception("The paired ja_res.bin is not a supported JF03 v3 resource image.");
            FirmwarePackage parsed = FirmwarePackage.parse(fw);
            if (parsed.error != null) throw new Exception(parsed.error);
            parsed.requireImage();
            return new Object[]{parsed, ja};
        }, (value, error) -> {
            if (error != null) { fileLabel.setTextColor(Ui.DANGER); fileLabel.setText("RxJa download failed: " + error.getMessage()); return; }
            pack = (FirmwarePackage)value[0];
            pairedJapaneseData = (byte[])value[1];
            selectedRxJaVersion = release.version;
            fileLabel.setTextColor(Ui.MUTED);
            fileLabel.setText("UVK1-RxJa v" + release.version + " · firmware " + pack.image.length
                    + " B · paired ja_res.bin " + pairedJapaneseData.length + " B (SHA-256 verified)");
            finishProgress("Matching RxJa release downloaded", Ui.OK);
        });
    }

    /**
     * Download a regular upstream/community firmware entry.
     * RxJa releases use downloadRxJa() because their Japanese resource image
     * must be fetched and version-paired separately.
     */
    private void downloadFirmware(Catalog.Entry entry) {
        pairedJapaneseData = null;
        selectedRxJaVersion = null;
        runLocal("firmware-download", progress -> {
            progress.publish(2, "Downloading " + entry.label() + "…");
            byte[] bytes = Catalog.download(entry.url, progress, 2, 88, entry.sha256);
            FirmwarePackage parsed = FirmwarePackage.parse(bytes);
            if (parsed.error != null) throw new Exception(parsed.error);
            parsed.requireImage();
            return parsed;
        }, (value, error) -> {
            if (error != null) {
                fileLabel.setTextColor(Ui.DANGER);
                fileLabel.setText("Firmware download failed: " + error.getMessage());
                finishProgress("Firmware download failed", Ui.DANGER);
                return;
            }
            pack = (FirmwarePackage) value;
            fileLabel.setTextColor(Ui.MUTED);
            fileLabel.setText(entry.label() + " · image " + pack.image.length + " bytes"
                    + (pack.assets != null
                    ? " · assets " + pack.assets.length + " bytes (" + pack.buildId() + ")"
                    : " · no asset pack"));
            finishProgress("Firmware downloaded and validated", Ui.OK);
        });
    }

    private void confirmFlash() {
        if (pack == null) {
            app.toast("Choose a firmware file first.");
            return;
        }
        String extra = pack.assets != null ? "\n\nThe package also carries firmware assets, "
                + "which are written after the radio restarts." : "";
        new AlertDialog.Builder(app)
                .setTitle("Flash this firmware?")
                .setMessage("The application region of the radio is overwritten. Keep the cable "
                        + "plugged in. A half-written image means re-flashing from the start."
                        + extra)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Flash", (dialog, which) -> startFlash())
                .show();
    }

    private void startFlash() {
        if (isBusy()) {
            app.toast("Please wait for the current operation.");
            return;
        }
        setProgress(0, "Checking USB devices…");
        clearLog();

        /* Permissions must be granted on the UI thread, one dialog at a time. */
        List<UsbDevice> devices = app.usb.devices();
        requestNext(devices, 0, () -> {
            final FirmwarePackage firmware = pack;
            final byte[] japanese = pairedJapaneseData == null ? null : pairedJapaneseData.clone();
            final String rxjaVersion = selectedRxJaVersion;
            runLocal("flash-firmware", progress -> {
                progress.publish(1, "Looking for the bootloader…");
                Radio.Bootloader boot = findBootloader(progress);
                progress.publish(5, "Bootloader " + boot.version + " · compatibility check");
                if (Catalog.compareVersions(boot.version, "7.00.07") < 0)
                    throw new Exception("Incompatible bootloader " + boot.version + ". RxJa requires bootloader 7.00.07 or later.");
                progress.publish(6, "Bootloader handshake…");
                app.radio.bootloaderHandshake(boot.version);

                progress.publish(8, "Writing the image…");
                app.radio.programImage(firmware.image, progress);

                progress.publish(96, "Waiting for the radio to restart…");
                waitForFirmware(120000, progress);

                if (firmware.assets != null) {
                    progress.publish(97, "Writing firmware assets…");
                    writeAssets(firmware, progress);
                }
                if (japanese != null) {
                    progress.publish(97, "Checking RxJa Japanese-data support…");
                    Radio.RxJaInfo info = app.radio.rxjaInfo(1800);
                    if (info == null || !info.hasJapaneseData())
                        throw new Exception("RxJa firmware started, but its Japanese-data protocol was not detected. Japanese data was not written.");
                    app.radio.rxjaJapaneseHello(2000);
                    progress.publish(98, "Writing matching ja_res.bin…");
                    app.radio.uploadRxJaJapaneseData(japanese, progress);
                }
                return true;
            }, (value, error) -> {
                if (error != null) {
                    finishProgress("Flashing failed: " + error.getMessage(), Ui.DANGER);
                    return;
                }
                finishProgress(rxjaVersion != null
                        ? "RxJa v" + rxjaVersion + " installed; paired Japanese data read-back verified. Restart the radio if needed."
                        : "Firmware installed. You can unplug the radio.", Ui.OK);
            });
        });
    }

    private void requestNext(List<UsbDevice> devices, int index, Runnable done) {
        if (index >= devices.size()) {
            done.run();
            return;
        }
        app.requestDeviceAccess(devices.get(index), ok -> requestNext(devices, index + 1, done));
    }

    /* --------------------------- bootloader ------------------------------- */

    private Radio.Bootloader findBootloader(Worker.Progress progress) throws Exception {
        List<UsbDevice> devices = app.usb.devices();
        for (UsbDevice device : devices) {
            if (app.usb.manager() == null || !app.usb.manager().hasPermission(device)) continue;
            progress.publish(2, "Probing " + UsbSession.name(device));
            if (!app.openDevice(device)) continue;
            try {
                return app.radio.waitForBootloader(progress);
            } catch (Exception ignored) {
                /* not this one */
            }
        }
        throw new Exception("No bootloader. Hold PTT, power the radio on, then plug the cable.");
    }

    private void waitForFirmware(long timeoutMs, Worker.Progress progress) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        int silent = 0;
        boolean askedPermission = false;

        while (System.currentTimeMillis() < deadline) {
            if (!app.usb.attached(UsbSession.VID, UsbSession.PID)) {
                app.link.close();
                Thread.sleep(500);
                continue;
            }
            UsbDevice device = app.usb.find(UsbSession.VID, UsbSession.PID);
            if (device == null) {
                Thread.sleep(500);
                continue;
            }
            if (app.usb.manager() == null || !app.usb.manager().hasPermission(device)) {
                if (!askedPermission) {
                    askedPermission = true;
                    final UsbDevice target = device;
                    app.runOnUi(() -> app.requestDeviceAccess(target, ok -> { }));
                }
                Thread.sleep(700);
                continue;
            }

            askedPermission = false;
            if (!app.link.isOpen()) app.openDevice(device);
            if (app.radio.probe(1000)) {
                progress.publish(99, "Radio is back: " + app.radio.deviceInfo(1000));
                return;
            }

            if (++silent >= 5) {
                silent = 0;
                app.link.close();
                Thread.sleep(300);
                app.openDevice(device);
            }
            Thread.sleep(500);
        }
        throw new Exception("The radio did not come back after flashing. Unplug and replug it.");
    }

    private void writeAssets(FirmwarePackage firmware, Worker.Progress progress) throws Exception {
        Radio.AssetInfo info = app.radio.assetInfo(Radio.ASSET_RUNNING_SLOT, 3000);
        String buildId = firmware.buildId();
        if (!buildId.isEmpty() && !info.runningBuildId.isEmpty() && !buildId.equals(info.runningBuildId)) {
            throw new Exception("The running firmware does not match the asset pack ("
                    + buildId + " vs " + info.runningBuildId + ")");
        }
        app.radio.writeAssetPack(Radio.ASSET_RUNNING_SLOT, firmware.assets, progress);
    }
}
