package ro.reflex.uvstudio;

import android.app.AlertDialog;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.charset.Charset;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Native RxJa memory-channel editor, binary layout port and radio transfer.
 * Radio writes are backed up, restricted to changed 8-byte blocks, read back
 * for verification, and followed by a radio reboot.
 */
final class MemoryScreen extends ToolScreen {

    private static final int CHANNEL_COUNT = 1024;
    private final TreeMap<Integer, Channel> channels = new TreeMap<>();
    private EditText filter;
    private LinearLayout list;
    private TextView count;
    private CheckBox showEmptyChannels;
    private boolean showEmpty = false;
    private byte[] radioSnapshot;
    private Radio.RxJaInfo radioInfo;
    private File lastBackup;

    private static final class Channel {
        int number;
        int power;
        String name = "";
        double frequency;
        String duplex = "";
        double offset;
        String tone = "";
        double txTone = 88.5;
        double rxTone = 88.5;
        String dtcs = "023";
        String rxDtcsCode = "023";
        String polarity = "NN";
        String mode = "FM";
        double step = 5.0;
        String skip = "";
        String comment = "";
        String scanList = "";
        String crossMode = "Tone->Tone";
        RxJaMemoryMap.Channel radioChannel;
        String initialTone = "";
        double initialRxTone = 88.5;
        boolean chirpCsv;

        Channel copy() {
            Channel c = new Channel();
            c.number = number; c.power=power; c.name = name; c.frequency = frequency;
            c.duplex = duplex; c.offset = offset; c.tone = tone;
            c.txTone = txTone; c.rxTone = rxTone; c.dtcs = dtcs; c.rxDtcsCode=rxDtcsCode;
            c.polarity = polarity; c.mode = mode; c.step = step;
            c.skip = skip; c.comment = comment; c.scanList = scanList; c.crossMode = crossMode;
            c.radioChannel = radioChannel == null ? null : radioChannel.copy();
            c.initialTone = initialTone; c.initialRxTone = initialRxTone; c.chirpCsv=chirpCsv;
            return c;
        }
    }

    MemoryScreen(MainActivity app, RadioLink link) {
        super(app, link, "Memory channels · RxJa",
                "Read, edit and write the 1,024 RxJa memory channels. CHIRP-compatible CSV is supported.");
    }

    @Override
    protected void build() {
        LinearLayout warning = plain();
        TextView warningText = Ui.body(app,
                "RxJa memory transfer requires F4HWN firmware v5 or later. Before writing, the app saves a full binary backup, writes only changed 8-byte-aligned blocks, verifies them, then reboots the radio.");
        warningText.setTextColor(Ui.WARN);
        warning.addView(warningText);

        LinearLayout actions = section("CHANNEL DATA");
        LinearLayout row1 = Ui.row(app);
        actions.addView(row1);
        rowButton(row1, "Read radio", 1, v -> readFromRadio());
        rowButton(row1, "Write radio", 2, v -> confirmWriteToRadio());
        LinearLayout row2 = Ui.row(app);
        row2.setPadding(0, Ui.dp(app, 8), 0, 0);
        actions.addView(row2);
        rowButton(row2, "Import CSV", 0, v -> importCsv());
        rowButton(row2, "Export CSV", 1, v -> exportCsv());
        LinearLayout row3 = Ui.row(app);
        row3.setPadding(0, Ui.dp(app, 8), 0, 0);
        actions.addView(row3);
        rowButton(row3, "Add channel", 0, v -> addChannel());
        rowButton(row3, "Clear all", 2, v -> clearAll());
        LinearLayout row4 = Ui.row(app);
        row4.setPadding(0, Ui.dp(app, 8), 0, 0);
        actions.addView(row4);
        rowButton(row4, "Export last radio backup", 3, v -> exportBackup());
        LinearLayout row5 = Ui.row(app);
        row5.setPadding(0, Ui.dp(app, 8), 0, 0);
        actions.addView(row5);
        rowButton(row5, "Load Japan frequency preset (299)", 0, v -> loadJapanPreset());

        LinearLayout filterCard = section("CHANNEL LIST");
        TextView scanNamesToggle = Ui.body(app, "SCAN LIST NAMES  ▾");
        scanNamesToggle.setTextColor(Ui.ACCENT);
        scanNamesToggle.setPadding(0, Ui.dp(app, 4), 0, Ui.dp(app, 8));
        filterCard.addView(scanNamesToggle);
        LinearLayout scanNamesPanel = Ui.column(app, 0);
        filterCard.addView(scanNamesPanel, Ui.matchWrap());
        boolean showScanNames = app.getSharedPreferences("rxja_tools", android.content.Context.MODE_PRIVATE)
                .getBoolean("show_scan_list_names", false);
        scanNamesPanel.setVisibility(showScanNames ? View.VISIBLE : View.GONE);
        scanNamesToggle.setText(showScanNames ? "SCAN LIST NAMES  ▴" : "SCAN LIST NAMES  ▾");
        addScanListNames(scanNamesPanel);
        scanNamesToggle.setOnClickListener(v -> {
            boolean visible = scanNamesPanel.getVisibility() != View.VISIBLE;
            scanNamesPanel.setVisibility(visible ? View.VISIBLE : View.GONE);
            scanNamesToggle.setText(visible ? "SCAN LIST NAMES  ▴" : "SCAN LIST NAMES  ▾");
            app.getSharedPreferences("rxja_tools", android.content.Context.MODE_PRIVATE)
                    .edit().putBoolean("show_scan_list_names", visible).apply();
        });
        filter = new EditText(app);
        filter.setSingleLine(true);
        filter.setTextColor(Ui.TEXT);
        filter.setHintTextColor(Ui.MUTED);
        filter.setHint("Filter by channel, name or frequency");
        filter.setTextSize(14);
        filter.setPadding(Ui.dp(app, 10), Ui.dp(app, 9), Ui.dp(app, 10), Ui.dp(app, 9));
        filter.setBackground(Ui.rounded(Ui.BG, Ui.dp(app, 9), Ui.LINE, 1));
        filterCard.addView(filter, Ui.matchWrap());
        count = Ui.body(app, "0 / 1024 channels");
        count.setPadding(0, Ui.dp(app, 8), 0, Ui.dp(app, 6));
        filterCard.addView(count);
        showEmpty = app.getSharedPreferences("rxja_tools", android.content.Context.MODE_PRIVATE)
                .getBoolean("show_empty_memory_channels", false);
        showEmptyChannels = new CheckBox(app);
        showEmptyChannels.setText("Show empty channels / 空きチャンネルを表示");
        showEmptyChannels.setTextColor(Ui.TEXT);
        showEmptyChannels.setTextSize(14);
        showEmptyChannels.setButtonTintList(android.content.res.ColorStateList.valueOf(Ui.ACCENT));
        showEmptyChannels.setChecked(showEmpty);
        filterCard.addView(showEmptyChannels, Ui.matchWrap());
        showEmptyChannels.setOnCheckedChangeListener((button, checked) -> {
            showEmpty = checked;
            app.getSharedPreferences("rxja_tools", android.content.Context.MODE_PRIVATE)
                    .edit().putBoolean("show_empty_memory_channels", checked).apply();
            refreshList();
        });
        list = Ui.column(app, 0);
        filterCard.addView(list, Ui.matchWrap());
        filter.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { refreshList(); }
            @Override public void afterTextChanged(Editable s) { }
        });
        note("RxJa channel names are stored by the radio as Shift_JIS, up to 10 bytes (normally 5 full-width Japanese characters). CSV files are UTF-8. Comments are kept in CSV only.");
        refreshList();
    }

    /** Local display labels for scan lists. These labels are deliberately not part of CSV or radio data. */
    private void addScanListNames(LinearLayout parent) {
        android.content.SharedPreferences prefs = app.getSharedPreferences("rxja_tools", android.content.Context.MODE_PRIVATE);
        TextView help = Ui.body(app, "Scan List 1–24 names (3 alphanumeric characters). Local display only; not exported to CSV or written to the radio.");
        help.setTextColor(Ui.MUTED);
        help.setPadding(0, Ui.dp(app, 6), 0, Ui.dp(app, 6));
        parent.addView(help);
        for (int i = 1; i <= 24; i++) {
            final int number = i;
            LinearLayout line = Ui.row(app);
            line.setGravity(android.view.Gravity.CENTER_VERTICAL);
            TextView label = Ui.body(app, "Scan List " + i);
            line.addView(label, new LinearLayout.LayoutParams(Ui.dp(app, 105), ViewGroup.LayoutParams.WRAP_CONTENT));
            EditText alias = new EditText(app);
            alias.setSingleLine(true);
            alias.setText(prefs.getString("scan_list_name_" + i, ""));
            alias.setHint("ABC");
            alias.setTextColor(Ui.TEXT);
            alias.setHintTextColor(Ui.MUTED);
            alias.setTextSize(14);
            alias.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            alias.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(3), (source, start, end, dest, dstart, dend) -> {
                StringBuilder clean = new StringBuilder();
                for (int j = start; j < end; j++) {
                    char ch = Character.toUpperCase(source.charAt(j));
                    if ((ch >= 'A' && ch <= 'Z') || (ch >= '0' && ch <= '9')) clean.append(ch);
                }
                return clean.toString();
            }});
            alias.setPadding(Ui.dp(app, 9), Ui.dp(app, 5), Ui.dp(app, 9), Ui.dp(app, 5));
            alias.setBackground(Ui.rounded(Ui.BG, Ui.dp(app, 7), Ui.LINE, 1));
            line.addView(alias, new LinearLayout.LayoutParams(Ui.dp(app, 76), Ui.dp(app, 40)));
            alias.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                    prefs.edit().putString("scan_list_name_" + number, s.toString()).apply();
                    refreshList();
                }
                @Override public void afterTextChanged(Editable e) { }
            });
            LinearLayout.LayoutParams lp = Ui.matchWrap();
            lp.bottomMargin = Ui.dp(app, 4);
            parent.addView(line, lp);
        }
    }

    private String scanListDisplayName(String value) {
        if (value == null) return "";
        String scan = value.trim().toUpperCase(Locale.ROOT);
        if (scan.isEmpty() || scan.equals("OFF") || scan.equals("0") || scan.equals("ALL")) return "";
        try {
            int n = Integer.parseInt(scan);
            if (n < 1 || n > 24) return "";
            String alias = app.getSharedPreferences("rxja_tools", android.content.Context.MODE_PRIVATE)
                    .getString("scan_list_name_" + n, "").trim();
            // Channel-list column: show only the list number and its optional 3-character name.
            return String.valueOf(n) + (alias.isEmpty() ? "" : " " + alias);
        } catch (NumberFormatException e) { return ""; }
    }

    private String normalizeScanList(String value) {
        if (value == null || value.trim().isEmpty()) return "OFF";
        String scan = value.trim().toUpperCase(Locale.ROOT);
        return scan.equals("0") ? "OFF" : scan;
    }

    private int parseScanListNumber(String value) {
        String scan = normalizeScanList(value);
        if (scan.equals("OFF")) return 0;
        if (scan.equals("ALL")) return 25;
        try { int n = Integer.parseInt(scan); return n >= 1 && n <= 24 ? n : 0; }
        catch (NumberFormatException e) { return 0; }
    }

    private String scanListOptionLabel(int number) {
        if (number == 0) return "OFF";
        if (number == 25) return "ALL";
        return scanListDisplayName(String.valueOf(number));
    }

    private void refreshList() {
        if (list == null) return;
        list.removeAllViews();
        String q = filter == null ? "" : filter.getText().toString().trim().toLowerCase(Locale.ROOT);
        int shown = 0;
        int occupiedShown = 0;
        int emptyShown = 0;
        int first = 1;
        int last = CHANNEL_COUNT;
        for (int number = first; number <= last; number++) {
            Channel c = channels.get(number);
            if (c == null) {
                if (!showEmpty || !q.isEmpty()) continue;
                LinearLayout item = Ui.card(app);
                item.setPadding(Ui.dp(app, 11), Ui.dp(app, 9), Ui.dp(app, 11), Ui.dp(app, 9));
                LinearLayout.LayoutParams p = Ui.matchWrap();
                p.bottomMargin = Ui.dp(app, 7);
                item.setLayoutParams(p);
                LinearLayout top = Ui.row(app);
                TextView ch = Ui.text(app, String.format(Locale.US, "%04d", number), 12, Ui.MUTED, true);
                ch.setTypeface(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD);
                top.addView(ch, new LinearLayout.LayoutParams(Ui.dp(app, 48), ViewGroup.LayoutParams.WRAP_CONTENT));
                TextView empty = Ui.text(app, "空きチャンネル  ·  Empty", 14, Ui.MUTED, false);
                top.addView(empty, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                TextView add = Ui.text(app, "EDIT  ›", 11, Ui.ACCENT, true);
                top.addView(add);
                item.addView(top);
                final int emptyNumber = number;
                item.setOnClickListener(v -> {
                    Channel newChannel = new Channel();
                    newChannel.number = emptyNumber;
                    editDialog(newChannel, true);
                });
                list.addView(item);
                shown++;
                emptyShown++;
                continue;
            }

            String searchable = (c.number + " " + c.name + " " + c.frequency + " " + c.mode).toLowerCase(Locale.ROOT);
            if (!q.isEmpty() && !searchable.contains(q)) continue;
            LinearLayout item = Ui.card(app);
            item.setPadding(Ui.dp(app, 11), Ui.dp(app, 9), Ui.dp(app, 11), Ui.dp(app, 9));
            LinearLayout.LayoutParams p = Ui.matchWrap();
            p.bottomMargin = Ui.dp(app, 7);
            item.setLayoutParams(p);
            LinearLayout top = Ui.row(app);
            TextView ch = Ui.text(app, String.format(Locale.US, "%04d", c.number), 12, Ui.ACCENT, true);
            ch.setTypeface(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD);
            top.addView(ch, new LinearLayout.LayoutParams(Ui.dp(app, 48), ViewGroup.LayoutParams.WRAP_CONTENT));
            TextView name = Ui.text(app, c.name.isEmpty() ? "(no name)" : c.name, 14, Ui.TEXT, true);
            top.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView edit = Ui.text(app, "EDIT  ›", 11, Ui.ACCENT, true);
            top.addView(edit);
            item.addView(top);
            String detail = String.format(Locale.US, "%.5f MHz  ·  %.2f kHz step", c.frequency, c.step);
            if (!c.tone.isEmpty()) detail += "  ·  RX tone " + c.rxTone;
            TextView sub = Ui.body(app, detail);
            sub.setPadding(0, Ui.dp(app, 4), 0, 0);
            item.addView(sub);
            TextView modeCell = Ui.body(app, "MODE  " + c.mode + "  ▾");
            modeCell.setTextColor(Ui.ACCENT);
            modeCell.setPadding(Ui.dp(app, 8), Ui.dp(app, 7), Ui.dp(app, 8), Ui.dp(app, 7));
            modeCell.setBackground(Ui.rounded(Ui.BG, Ui.dp(app, 7), Ui.LINE, 1));
            LinearLayout.LayoutParams modeParams = Ui.matchWrap();
            modeParams.topMargin = Ui.dp(app, 5);
            item.addView(modeCell, modeParams);
            modeCell.setOnClickListener(v -> selectChannelMode(c));
            String scanLabel = scanListDisplayName(c.scanList);
            if (!scanLabel.isEmpty()) {
                TextView scanInfo = Ui.body(app, scanLabel);
                scanInfo.setTextColor(Ui.ACCENT);
                scanInfo.setPadding(0, Ui.dp(app, 3), 0, 0);
                item.addView(scanInfo);
            }
            item.setOnClickListener(v -> editChannel(c.number));
            list.addView(item);
            shown++;
            occupiedShown++;
        }
        count.setText(occupiedShown + " occupied · " + emptyShown + " empty shown · "
                + channels.size() + " / " + CHANNEL_COUNT + " channels used");
        if (shown == 0) {
            TextView empty = Ui.body(app, channels.isEmpty()
                    ? "No channels yet. Import a CHIRP CSV file or add a channel."
                    : "No channels match this filter.");
            empty.setPadding(Ui.dp(app, 8), Ui.dp(app, 16), Ui.dp(app, 8), Ui.dp(app, 16));
            list.addView(empty);
        }
    }

    private static final class ReadResult {
        final byte[] image; final List<Channel> channels; final Radio.RxJaInfo info; final String firmware;
        ReadResult(byte[] image, List<Channel> channels, Radio.RxJaInfo info, String firmware) {
            this.image=image; this.channels=channels; this.info=info; this.firmware=firmware;
        }
    }
    private static final class WriteResult {
        final byte[] image; final int blocks; final File backup;
        WriteResult(byte[] image,int blocks,File backup){this.image=image;this.blocks=blocks;this.backup=backup;}
    }

    private void readFromRadio() {
        if (!channels.isEmpty() || radioSnapshot != null) {
            new AlertDialog.Builder(app).setTitle("Read radio memory?")
                    .setMessage("The current local channel list and any unsaved edits will be replaced by the radio contents.")
                    .setNegativeButton("Cancel", null).setPositiveButton("Continue", (d,w) -> startRead()).show();
        } else startRead();
    }

    private void startRead() {
        withRadio("rxja-memory-read", progress -> {
            String firmware = app.radio.deviceInfo(5000);
            requireRxJaFirmware(firmware);
            Radio.RxJaInfo info = app.radio.rxjaInfo(1000);
            byte[] image = app.radio.readRxJaMemory(progress);
            List<Channel> decoded = new ArrayList<>();
            for (RxJaMemoryMap.Channel source : RxJaMemoryMap.decodeAll(image)) decoded.add(fromRadio(source));
            return new ReadResult(image, decoded, info, firmware);
        }, (result,error) -> {
            if (error != null) return;
            channels.clear(); for (Channel c : result.channels) channels.put(c.number,c);
            radioSnapshot=result.image; radioInfo=result.info;
            refreshList();
            String extra = "Read " + channels.size() + " channels from " + result.firmware + ".";
            if (radioInfo == null || !radioInfo.hasShiftJisNames()) extra += " This firmware may not display Japanese channel names.";
            else if (!radioInfo.hasJapaneseData()) extra += " Japanese character data is not installed in the radio.";
            finishProgress(extra, Ui.OK);
            app.toast("Radio memory read complete.");
        });
    }

    private void confirmWriteToRadio() {
        if (channels.isEmpty() && radioSnapshot == null) { app.toast("No channels to write."); return; }
        new AlertDialog.Builder(app).setTitle("Write memory channels to radio?")
                .setMessage("IMPORTANT: the radio will be changed to match this entire table. Any channel currently in the radio but absent from this table will be deleted. The app first reads the radio and saves a full binary backup in app storage, then writes only changed blocks, verifies them by reading back, and reboots the radio. Do not disconnect the cable or power off during the operation.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Write to radio", (d,w) -> writeToRadio()).show();
    }

    private void writeToRadio() {
        withRadio("rxja-memory-write", progress -> {
            String firmware = app.radio.deviceInfo(5000);
            requireRxJaFirmware(firmware);
            Radio.RxJaInfo info = app.radio.rxjaInfo(1000);
            byte[] fresh = app.radio.readRxJaMemory(progress);
            List<RxJaMemoryMap.Channel> model = new ArrayList<>();
            for (Channel c : channels.values()) model.add(toRadio(c));
            byte[] target = RxJaMemoryMap.buildImage(fresh, model);
            List<RxJaMemoryMap.WriteBlock> writes = RxJaMemoryMap.planWrites(fresh, target);
            if (writes.isEmpty()) return new WriteResult(fresh,0,null);
            File backup = new File(app.getFilesDir(), "uvk1-memory-backup-" + System.currentTimeMillis() + ".bin");
            try (FileOutputStream out = new FileOutputStream(backup)) { out.write(fresh); out.getFD().sync(); }
            int total=0, done=0; for (RxJaMemoryMap.WriteBlock b : writes) total += b.data.length;
            for (RxJaMemoryMap.WriteBlock b : writes) {
                if (progress.isCancelled()) throw new IOException("Cancelled");
                app.radio.writeRxJaMemory(b.address,b.data,progress);
                done += b.data.length;
                progress.publish(done*100/total,"Writing changed memory blocks");
            }
            for (RxJaMemoryMap.WriteBlock b : writes) {
                byte[] got=app.radio.readRxJaMemoryRange(b.address,b.data.length,progress);
                if (!java.util.Arrays.equals(got,b.data)) throw new IOException(String.format("Read-back verification failed at 0x%04X",b.address));
            }
            app.radio.reboot();
            return new WriteResult(target,writes.size(),backup);
        }, (result,error) -> {
            if (error != null) return;
            radioSnapshot=result.image;
            if(result.backup!=null) lastBackup=result.backup;
            Map<Integer,String> comments=new TreeMap<>(); for(Channel c:channels.values()) comments.put(c.number,c.comment);
            channels.clear(); for(RxJaMemoryMap.Channel source:RxJaMemoryMap.decodeAll(result.image)) {
                Channel updated=fromRadio(source); updated.comment=comments.getOrDefault(updated.number,""); channels.put(updated.number,updated);
            }
            refreshList();
            if (result.blocks==0) { finishProgress("Radio memory already matches the editor; nothing to write.",Ui.OK); return; }
            finishProgress("Wrote and verified " + result.blocks + " blocks. Radio rebooted. Backup: " + result.backup.getAbsolutePath(),Ui.OK);
            app.toast("Memory write and verification complete.");
        });
    }

    private static void requireRxJaFirmware(String firmware) throws IOException {
        java.util.regex.Matcher m=java.util.regex.Pattern.compile("F4HWN\\s+v(\\d+)",java.util.regex.Pattern.CASE_INSENSITIVE).matcher(firmware==null?"":firmware);
        if(!m.find() || Integer.parseInt(m.group(1))<5) throw new IOException("Unsupported firmware: " + firmware + " (F4HWN v5 or later is required)");
    }

    private static Channel fromRadio(RxJaMemoryMap.Channel source) {
        Channel c=new Channel(); c.number=source.number; c.name=source.name; c.frequency=source.frequencyHz/1000000.0;
        c.offset=source.offsetHz/1000000.0; c.duplex=source.duplex; c.mode=source.mode; c.step=source.stepHz/1000.0; c.power=source.power;
        c.scanList=source.scanList==0?"OFF":source.scanList==25?"ALL":String.valueOf(source.scanList);
        c.radioChannel=source.copy();
        if("Tone".equals(source.rxTone.mode)){c.tone="Tone";c.rxTone=source.rxTone.value/10.0;}
        else if("DTCS".equals(source.rxTone.mode)){c.tone="DTCS";c.dtcs=String.format(Locale.US,"%03d",source.rxTone.value);c.polarity="N"+source.rxTone.polarity;}
        else {c.tone="";c.rxTone=88.5;}
        c.initialTone=c.tone;c.initialRxTone=c.rxTone;c.chirpCsv=false;
        return c;
    }

    private static RxJaMemoryMap.Channel toRadio(Channel c) throws IOException {
        RxJaMemoryMap.Channel m=c.radioChannel==null?new RxJaMemoryMap.Channel():c.radioChannel.copy();
        m.number=c.number;m.name=c.name;m.frequencyHz=Math.round(c.frequency*1000000.0);m.offsetHz=Math.round(c.offset*1000000.0);
        if(m.frequencyHz<18000000L||m.frequencyHz>1300000000L)throw new IOException("Frequency out of RxJa range on channel "+c.number);
        if(!java.util.Arrays.asList(RxJaMemoryMap.MODES).contains(c.mode))throw new IOException("Unsupported mode on channel "+c.number+": "+c.mode);
        m.duplex=c.duplex;m.mode=c.mode;m.stepHz=(int)Math.round(c.step*1000.0);
        if(c.radioChannel==null)m.power=c.power;
        boolean validStep=false;for(int v:RxJaMemoryMap.STEPS)if(v==m.stepHz)validStep=true;
        if(!validStep)throw new IOException("Unsupported step on channel "+c.number+": "+c.step);
        String scan=c.scanList==null?"OFF":c.scanList.trim().toUpperCase(Locale.ROOT);
        if(scan.isEmpty()||scan.equals("OFF")||scan.equals("0"))m.scanList=0;
        else if(scan.equals("ALL"))m.scanList=25;
        else {try{m.scanList=Integer.parseInt(scan);}catch(NumberFormatException e){throw new IOException("Invalid scan list for channel "+c.number);}}
        if(m.scanList<0||m.scanList>25)throw new IOException("Scan list must be OFF, 1–24 or ALL (channel "+c.number+")");
        if(c.chirpCsv) {
            String tm=c.tone==null?"":c.tone;
            if(tm.equals("Tone")){m.txTone=new RxJaMemoryMap.Tone();m.txTone.mode="Tone";m.txTone.value=(int)Math.round(c.txTone*10);m.rxTone=new RxJaMemoryMap.Tone();}
            else if(tm.equals("TSQL")){m.txTone=new RxJaMemoryMap.Tone();m.txTone.mode="Tone";m.txTone.value=(int)Math.round(c.rxTone*10);m.rxTone=m.txTone.copy();}
            else if(tm.equals("DTCS")){RxJaMemoryMap.Tone tx=csvTone("DTCS",c.txTone,c.dtcs,c.polarity.length()>0?c.polarity.substring(0,1):"N");RxJaMemoryMap.Tone rx=csvTone("DTCS",c.rxTone,c.dtcs,c.polarity.length()>1?c.polarity.substring(1,2):"N");m.txTone=tx;m.rxTone=rx;}
            else if(tm.equals("Cross")){
                String[] pair=c.crossMode.split("->",-1);if(pair.length!=2)throw new IOException("Invalid CrossMode on channel "+c.number);
                m.txTone=csvTone(pair[0],c.txTone,c.dtcs,c.polarity.length()>0?c.polarity.substring(0,1):"N");
                m.rxTone=csvTone(pair[1],c.rxTone,c.rxDtcsCode,c.polarity.length()>1?c.polarity.substring(1,2):"N");
            }
            else if(tm.isEmpty()){m.txTone=new RxJaMemoryMap.Tone();m.rxTone=new RxJaMemoryMap.Tone();}
        } else if(c.radioChannel==null || !c.tone.equals(c.initialTone) || Math.abs(c.rxTone-c.initialRxTone)>0.001) {
            RxJaMemoryMap.Tone t=new RxJaMemoryMap.Tone();
            if("Tone".equals(c.tone)){t.mode="Tone";t.value=(int)Math.round(c.rxTone*10);boolean ok=false;for(double v:RxJaMemoryMap.CTCSS)if(Math.abs(v-c.rxTone)<0.05)ok=true;if(!ok)throw new IOException("Unsupported CTCSS tone on channel "+c.number);}
            else if("DTCS".equals(c.tone)){t.mode="DTCS";try{t.value=Integer.parseInt(c.dtcs.trim());}catch(Exception e){throw new IOException("Invalid DCS code for channel "+c.number);}boolean ok=false;for(int v:RxJaMemoryMap.DTCS)if(v==t.value)ok=true;if(!ok)throw new IOException("Unsupported DCS code on channel "+c.number);t.polarity=c.polarity.length()>1?c.polarity.substring(1,2):"N";}
            m.rxTone=t;
        }
        return m;
    }

    private void exportBackup() {
        if(lastBackup==null || !lastBackup.isFile()) { app.toast("No radio backup is available yet."); return; }
        try {
            ByteArrayOutputStream out=new ByteArrayOutputStream();
            try(FileInputStream in=new FileInputStream(lastBackup)) { byte[] buffer=new byte[8192]; int n; while((n=in.read(buffer))>0)out.write(buffer,0,n); }
            app.saveFile(lastBackup.getName(),out.toByteArray());
        } catch(Exception e) { app.toast("Could not read the backup: "+e.getMessage()); }
    }

    private static RxJaMemoryMap.Tone csvTone(String mode,double toneValue,String dtcsValue,String polarity) throws IOException {
        RxJaMemoryMap.Tone tone=new RxJaMemoryMap.Tone();
        if("Tone".equals(mode)) {
            tone.mode="Tone";tone.value=(int)Math.round(toneValue*10);boolean found=false;
            for(double v:RxJaMemoryMap.CTCSS)if(Math.abs(v-toneValue)<0.05)found=true;
            if(!found)throw new IOException("Unsupported CTCSS tone: "+toneValue);
        } else if("DTCS".equals(mode)) {
            tone.mode="DTCS";try{tone.value=Integer.parseInt(dtcsValue.trim());}catch(Exception e){throw new IOException("Invalid DCS code: "+dtcsValue);}
            boolean found=false;for(int v:RxJaMemoryMap.DTCS)if(v==tone.value)found=true;
            if(!found)throw new IOException("Unsupported DCS code: "+tone.value);tone.polarity="R".equals(polarity)?"R":"N";
        }
        return tone;
    }

    private void addChannel() {
        int n = 1;
        while (n <= CHANNEL_COUNT && channels.containsKey(n)) n++;
        if (n > CHANNEL_COUNT) { app.toast("All 1024 channels are occupied."); return; }
        Channel c = new Channel(); c.number = n;
        editDialog(c, true);
    }

    private void selectChannelMode(Channel channel) {
        final String[] modes = RxJaMemoryMap.MODES;
        int selected = 0;
        for (int i = 0; i < modes.length; i++) {
            if (modes[i].equalsIgnoreCase(channel.mode)) { selected = i; break; }
        }
        new AlertDialog.Builder(app)
                .setTitle("Select Mode · Channel " + channel.number)
                .setSingleChoiceItems(modes, selected, (dialog, which) -> {
                    channel.mode = modes[which];
                    channels.put(channel.number, channel);
                    refreshList();
                    app.toast("Channel " + channel.number + " mode: " + channel.mode);
                    dialog.dismiss();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void editChannel(int number) {
        Channel c = channels.get(number);
        if (c != null) editDialog(c.copy(), false);
    }

    private EditText field(LinearLayout parent, String label, String value, int inputType) {
        TextView title = Ui.body(app, label);
        title.setPadding(0, Ui.dp(app, 7), 0, Ui.dp(app, 3));
        parent.addView(title);
        EditText edit = new EditText(app);
        edit.setSingleLine(true);
        edit.setText(value);
        edit.setTextColor(Ui.TEXT);
        edit.setTextSize(14);
        edit.setInputType(inputType);
        edit.setPadding(Ui.dp(app, 10), Ui.dp(app, 7), Ui.dp(app, 10), Ui.dp(app, 7));
        edit.setBackground(Ui.rounded(Ui.BG, Ui.dp(app, 8), Ui.LINE, 1));
        parent.addView(edit, Ui.matchWrap());
        return edit;
    }

    private String formatStep(double value) {
        if (Math.abs(value - Math.rint(value)) < 0.001) return String.format(Locale.US, "%.0f kHz", value);
        return String.format(Locale.US, "%.2f kHz", value).replaceAll("0+ kHz$", " kHz").replaceAll("\\. kHz$", " kHz");
    }

    private void editDialog(Channel c, boolean isNew) {
        ScrollView scroll = new ScrollView(app);
        LinearLayout form = Ui.column(app, Ui.dp(app, 16));
        scroll.addView(form, Ui.matchWrap());
        EditText name = field(form, "Name (Shift_JIS, max 10 bytes)", c.name, android.text.InputType.TYPE_CLASS_TEXT);
        EditText freq = field(form, "Frequency MHz", c.frequency == 0 ? "145.00000" : String.valueOf(c.frequency), android.text.InputType.TYPE_CLASS_NUMBER | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
        TextView modeTitle = Ui.body(app, "Mode（タップして選択）");
        modeTitle.setPadding(0, Ui.dp(app, 7), 0, Ui.dp(app, 3));
        form.addView(modeTitle);
        final String[] selectedMode = {c.mode == null || c.mode.trim().isEmpty() ? "FM" : c.mode.trim().toUpperCase(Locale.ROOT)};
        TextView mode = Ui.body(app, selectedMode[0] + "  ▾");
        mode.setTextColor(Ui.TEXT);
        mode.setTextSize(14);
        mode.setPadding(Ui.dp(app, 12), Ui.dp(app, 12), Ui.dp(app, 12), Ui.dp(app, 12));
        mode.setBackground(Ui.rounded(Ui.BG, Ui.dp(app, 8), Ui.LINE, 1));
        form.addView(mode, Ui.matchWrap());
        mode.setOnClickListener(v -> {
            String[] options = RxJaMemoryMap.MODES;
            int checked = 0;
            for (int i = 0; i < options.length; i++) {
                if (options[i].equalsIgnoreCase(selectedMode[0])) { checked = i; break; }
            }
            new AlertDialog.Builder(app).setTitle("Select Mode")
                    .setSingleChoiceItems(options, checked, (dialog, which) -> {
                        selectedMode[0] = options[which];
                        mode.setText(selectedMode[0] + "  ▾");
                        dialog.dismiss();
                    }).setNegativeButton("Cancel", null).show();
        });
        TextView stepTitle = Ui.body(app, "Step（タップして選択）");
        stepTitle.setPadding(0, Ui.dp(app, 7), 0, Ui.dp(app, 3));
        form.addView(stepTitle);
        final double[] stepValues = {5.0, 6.25, 8.33, 10.0, 12.5, 15.0,
                20.0, 25.0, 30.0, 50.0, 100.0, 125.0, 150.0, 200.0, 500.0};
        final String[] stepOptions = {"5 kHz", "6.25 kHz", "8.33 kHz", "10 kHz", "12.5 kHz", "15 kHz",
                "20 kHz", "25 kHz", "30 kHz", "50 kHz", "100 kHz", "125 kHz", "150 kHz", "200 kHz", "500 kHz"};
        final double[] selectedStep = {c.step > 0 ? c.step : 5.0};
        TextView step = Ui.body(app, formatStep(selectedStep[0]) + "  ▾");
        step.setTextColor(Ui.TEXT);
        step.setTextSize(14);
        step.setPadding(Ui.dp(app, 12), Ui.dp(app, 12), Ui.dp(app, 12), Ui.dp(app, 12));
        step.setBackground(Ui.rounded(Ui.BG, Ui.dp(app, 8), Ui.LINE, 1));
        form.addView(step, Ui.matchWrap());
        step.setOnClickListener(v -> {
            int checked = 0;
            for (int i = 0; i < stepValues.length; i++) {
                if (Math.abs(stepValues[i] - selectedStep[0]) < 0.01) { checked = i; break; }
            }
            new AlertDialog.Builder(app).setTitle("Select Step")
                    .setSingleChoiceItems(stepOptions, checked, (dialog, which) -> {
                        selectedStep[0] = stepValues[which];
                        step.setText(stepOptions[which] + "  ▾");
                        dialog.dismiss();
                    }).setNegativeButton("Cancel", null).show();
        });
        TextView scanTitle = Ui.body(app, "Scan List（タップして選択）");
        scanTitle.setPadding(0, Ui.dp(app, 7), 0, Ui.dp(app, 3));
        form.addView(scanTitle);
        final String[] selectedScan = {normalizeScanList(c.scanList)};
        TextView scan = Ui.body(app, scanListOptionLabel(parseScanListNumber(selectedScan[0])));
        scan.setTextColor(Ui.TEXT);
        scan.setTextSize(14);
        scan.setPadding(Ui.dp(app, 12), Ui.dp(app, 12), Ui.dp(app, 12), Ui.dp(app, 12));
        scan.setBackground(Ui.rounded(Ui.BG, Ui.dp(app, 8), Ui.LINE, 1));
        form.addView(scan, Ui.matchWrap());
        scan.setOnClickListener(v -> {
            String[] options = new String[26];
            options[0] = "OFF";
            for (int i = 1; i <= 24; i++) options[i] = scanListOptionLabel(i);
            options[25] = "ALL";
            int checked = parseScanListNumber(selectedScan[0]);
            new AlertDialog.Builder(app).setTitle("Select Scan List")
                    .setSingleChoiceItems(options, checked < 0 ? 0 : checked, (dialog, which) -> {
                        selectedScan[0] = which == 0 ? "OFF" : which == 25 ? "ALL" : String.valueOf(which);
                        scan.setText(options[which]);
                        dialog.dismiss();
                    }).setNegativeButton("Cancel", null).show();
        });
        String initialToneInput = "Tone".equals(c.tone) ? String.valueOf(c.rxTone)
                : "DTCS".equals(c.tone) ? "D" + c.dtcs + c.polarity.substring(Math.min(1,c.polarity.length())) : "";
        EditText rxTone = field(form, "RX tone (CTCSS Hz, DCS e.g. D023N, blank = none)", initialToneInput, android.text.InputType.TYPE_CLASS_TEXT);
        EditText comment = field(form, "Comment (CSV only)", c.comment, android.text.InputType.TYPE_CLASS_TEXT);

        AlertDialog.Builder builder = new AlertDialog.Builder(app).setTitle(isNew ? "Add channel " + c.number : "Edit channel " + c.number)
                .setView(scroll)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Save", (d, w) -> {
                    try {
                        c.name = name.getText().toString().trim();
                        validateJapaneseName(c.name);
                        c.frequency = Double.parseDouble(freq.getText().toString().trim());
                        if (c.frequency < 18 || c.frequency > 1300) throw new IllegalArgumentException("RxJa memory frequency must be between 18 and 1300 MHz.");
                        c.mode = selectedMode[0];
                        if (!java.util.Arrays.asList(RxJaMemoryMap.MODES).contains(c.mode)) throw new IllegalArgumentException("Unsupported mode: " + c.mode);
                        c.step = selectedStep[0];
                        c.scanList = selectedScan[0];
                        String toneText = rxTone.getText().toString().trim().toUpperCase(Locale.ROOT);
                        if (!toneText.equals(initialToneInput.toUpperCase(Locale.ROOT))) {
                            c.chirpCsv=false;
                            if (toneText.isEmpty()) { c.tone = ""; c.rxTone = 88.5; }
                            else if (toneText.startsWith("D")) {
                                String digits=toneText.substring(1).replaceAll("[NR]$", "");
                                c.dtcs=String.format(Locale.US,"%03d",Integer.parseInt(digits));
                                c.polarity="N"+(toneText.endsWith("R")?"R":"N"); c.tone="DTCS";
                            } else { c.rxTone = Double.parseDouble(toneText); c.tone = "Tone"; }
                        }
                        c.comment = comment.getText().toString();
                        c.initialTone=c.tone; c.initialRxTone=c.rxTone;
                        channels.put(c.number, c);
                        refreshList();
                    } catch (Exception e) {
                        app.toast("Channel not saved: " + e.getMessage());
                    }
                });
        if (!isNew) builder.setNeutralButton("Delete", (d, w) -> confirmDelete(c.number));
        builder.show();
    }

    private static void validateJapaneseName(String value) throws Exception {
        RxJaSjis.Encoded encoded=RxJaSjis.encodeName(value,10);
        if(!encoded.unsupported.isEmpty()) throw new IllegalArgumentException("Unsupported RxJa font character(s): " + encoded.unsupported);
        if(encoded.truncated) throw new IllegalArgumentException("Name exceeds the 10-byte Shift_JIS limit.");
    }

    private void confirmDelete(int number) {
        new AlertDialog.Builder(app).setTitle("Delete channel " + number + "?")
                .setMessage("This removes the channel from the local editing list.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Delete", (d, w) -> { channels.remove(number); refreshList(); })
                .show();
    }

    private void clearAll() {
        if (channels.isEmpty()) return;
        new AlertDialog.Builder(app).setTitle("Clear all channels?")
                .setMessage("This clears the local editing list only. No radio data is changed.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Clear", (d, w) -> { channels.clear(); refreshList(); })
                .show();
    }

    private void loadJapanPreset() {
        new AlertDialog.Builder(app).setTitle("Load Japan frequency preset?")
                .setMessage("Imports the RxJa project's bundled Japanese common-frequency list (299 channels) into the editor. The current local table will be replaced; the radio is not changed until you explicitly tap Write radio.")
                .setNegativeButton("Cancel", null).setPositiveButton("Load preset", (d, w) -> {
                    try (java.io.InputStream in = app.getAssets().open("presets/jp-common.csv");
                         ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                        byte[] buffer = new byte[8192]; int n;
                        while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
                        List<Channel> parsed = parseCsv(decodeCsv(out.toByteArray()));
                        channels.clear();
                        for (Channel c : parsed) channels.put(c.number, c);
                        radioSnapshot = null;
                        refreshList();
                        app.toast("Loaded " + parsed.size() + " preset channels. Review before writing.");
                    } catch (Exception e) {
                        app.toast("Preset import failed: " + e.getMessage());
                    }
                }).show();
    }

    private void importCsv() {
        // Some Android document providers label files created by older RxJa-Chirp
        // versions as application/octet-stream. Accept any file here and let
        // the CSV parser validate its contents instead of hiding valid exports.
        app.pickFile("*/*", null, (name, bytes) -> {
            if (bytes == null) return;
            try {
                List<Channel> parsed = parseCsv(decodeCsv(bytes));
                if (parsed.isEmpty()) throw new IOException("No channel rows were found.");
                new AlertDialog.Builder(app).setTitle("Import " + name)
                        .setMessage(parsed.size() + " channel(s) found. Replace the current list or merge by channel number?")
                        .setNegativeButton("Cancel", null)
                        .setNeutralButton("Merge", (d, w) -> { for (Channel c : parsed) channels.put(c.number, c); refreshList(); app.toast("CSV merged."); })
                        .setPositiveButton("Replace", (d, w) -> { channels.clear(); for (Channel c : parsed) channels.put(c.number, c); refreshList(); app.toast("CSV imported."); })
                        .show();
            } catch (Exception e) { app.toast("CSV import failed: " + e.getMessage()); }
        });
    }

    private void exportCsv() {
        if (channels.isEmpty()) { app.toast("There are no channels to export."); return; }
        StringBuilder csv = new StringBuilder("\uFEFFLocation,Name,Frequency,Duplex,Offset,Tone,rToneFreq,cToneFreq,DtcsCode,DtcsPolarity,RxDtcsCode,CrossMode,Mode,TStep,Skip,Power,Comment,ScanList\r\n");
        for (Channel c : channels.values()) {
            csv.append(c.number).append(',').append(csv(c.name)).append(',')
                    .append(String.format(Locale.US, "%.5f", c.frequency)).append(',')
                    .append(csv(c.duplex)).append(',').append(String.format(Locale.US, "%.5f", c.offset)).append(',')
                    .append(csv(c.tone)).append(',').append(String.format(Locale.US, "%.1f", c.txTone)).append(',')
                    .append(String.format(Locale.US, "%.1f", c.rxTone)).append(',').append(csv(c.dtcs)).append(',')
                    .append(csv(c.polarity)).append(',').append(csv(c.rxDtcsCode)).append(',').append(csv(c.crossMode)).append(',').append(csv(c.mode)).append(',')
                    .append(String.format(Locale.US, "%.2f", c.step)).append(',').append(csv(c.skip)).append(',')
                    .append(csv(powerLabel(c.power))).append(',').append(csv(c.comment)).append(',').append(csv(c.scanList)).append("\r\n");
        }
        app.saveFile("uvk1-rxja-memory.csv", csv.toString().getBytes(StandardCharsets.UTF_8), "text/csv");
    }

    private static String csv(String value) {
        String s = value == null ? "" : value;
        return "\"" + s.replace("\"", "\"\"") + "\"";
    }

    private static String decodeCsv(byte[] bytes) throws IOException {
        if(bytes.length>=2 && ((bytes[0]&255)==0xFF&&(bytes[1]&255)==0xFE || (bytes[0]&255)==0xFE&&(bytes[1]&255)==0xFF))
            throw new IOException("UTF-16 CSV is not supported; save as UTF-8 or Shift_JIS.");
        try {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString().replaceFirst("^\uFEFF","");
        } catch(java.nio.charset.CharacterCodingException e) {
            return new String(bytes,Charset.forName("Shift_JIS"));
        }
    }

    private static int parsePower(String value) {
        if(value==null||value.trim().isEmpty())return 0;
        String v=value.trim().toUpperCase(Locale.ROOT).replace("W","");
        try {
            double watts=Double.parseDouble(v); double[] levels={0.01,0.02,0.125,0.25,0.5,1,2,5};
            int best=0;for(int i=1;i<levels.length;i++)if(Math.abs(levels[i]-watts)<Math.abs(levels[best]-watts))best=i;return best;
        } catch(Exception e) { return 0; }
    }

    private static String powerLabel(int index) {
        double[] levels={0.01,0.02,0.125,0.25,0.5,1,2,5};
        double watts=levels[Math.max(0,Math.min(levels.length-1,index))];
        return (watts<1?String.format(Locale.US,"%.3g",watts):String.format(Locale.US,"%.1f",watts))+"W";
    }

    private static List<Channel> parseCsv(String source) throws IOException {
        List<List<String>> rows = parseRows(source);
        if (rows.isEmpty()) return Collections.emptyList();
        List<String> header = rows.get(0);
        java.util.HashMap<String, Integer> columns = new java.util.HashMap<>();
        for (int i = 0; i < header.size(); i++) columns.put(header.get(i).trim().toLowerCase(Locale.ROOT), i);
        if (!columns.containsKey("location") || !columns.containsKey("frequency"))
            throw new IOException("CHIRP CSV must contain Location and Frequency columns.");
        List<Channel> result = new ArrayList<>();
        for (int r = 1; r < rows.size(); r++) {
            List<String> row = rows.get(r);
            String location = cell(row, columns, "location");
            if (location.trim().isEmpty()) continue;
            Channel c = new Channel();
            try { c.number = Integer.parseInt(location.trim()); }
            catch (NumberFormatException e) { throw new IOException("Invalid channel number on CSV row " + (r + 1)); }
            if (c.number < 1 || c.number > CHANNEL_COUNT) throw new IOException("Channel number out of range on CSV row " + (r + 1));
            c.name = cell(row, columns, "name");
            try { validateJapaneseName(c.name); } catch (Exception e) { throw new IOException("Invalid Shift_JIS channel name on CSV row " + (r + 1) + ": " + e.getMessage()); }
            try { c.frequency = Double.parseDouble(cell(row, columns, "frequency").trim()); }
            catch (Exception e) { throw new IOException("Invalid frequency on CSV row " + (r + 1)); }
            c.duplex = cell(row, columns, "duplex");
            try { c.offset = number(cell(row, columns, "offset"), 0); } catch (Exception ignored) { }
            c.tone = cell(row, columns, "tone");
            c.chirpCsv = true;
            c.txTone = number(cell(row, columns, "rtonefreq"), 88.5);
            c.rxTone = number(cell(row, columns, "ctonefreq"), 88.5);
            c.dtcs = cell(row, columns, "dtcscode"); if (c.dtcs.isEmpty()) c.dtcs = "023";
            c.rxDtcsCode = cell(row, columns, "rxdtcscode"); if (c.rxDtcsCode.isEmpty()) c.rxDtcsCode = c.dtcs;
            c.crossMode = cell(row, columns, "crossmode"); if (c.crossMode.isEmpty()) c.crossMode = "Tone->Tone";
            c.polarity = cell(row, columns, "dtcspolarity"); if (c.polarity.isEmpty()) c.polarity = "NN";
            c.mode = cell(row, columns, "mode"); if (c.mode.isEmpty()) c.mode = "FM";
            c.step = number(cell(row, columns, "tstep"), 12.5);
            c.skip = cell(row, columns, "skip");
            c.power = parsePower(cell(row, columns, "power"));
            c.scanList = cell(row, columns, "scanlist");
            c.comment = cell(row, columns, "comment");
            result.add(c);
        }
        return result;
    }

    private static double number(String s, double fallback) {
        if (s == null || s.trim().isEmpty()) return fallback;
        return Double.parseDouble(s.trim());
    }

    private static String cell(List<String> row, Map<String, Integer> columns, String name) {
        Integer index = columns.get(name);
        return index == null || index < 0 || index >= row.size() ? "" : row.get(index);
    }

    /** Small RFC-4180 parser supporting quoted commas, quotes and newlines. */
    private static List<List<String>> parseRows(String text) throws IOException {
        List<List<String>> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        boolean quoted = false;
        String input = text != null && text.startsWith("\uFEFF") ? text.substring(1) : (text == null ? "" : text);
        for (int i = 0; i < input.length(); i++) {
            char ch = input.charAt(i);
            if (quoted) {
                if (ch == '"') {
                    if (i + 1 < input.length() && input.charAt(i + 1) == '"') { field.append('"'); i++; }
                    else quoted = false;
                } else field.append(ch);
            } else if (ch == '"' && field.length() == 0) quoted = true;
            else if (ch == ',') { row.add(field.toString()); field.setLength(0); }
            else if (ch == '\n' || ch == '\r') {
                if (ch == '\r' && i + 1 < input.length() && input.charAt(i + 1) == '\n') i++;
                row.add(field.toString()); field.setLength(0);
                if (!(row.size() == 1 && row.get(0).isEmpty())) rows.add(row);
                row = new ArrayList<>();
            } else field.append(ch);
        }
        if (quoted) throw new IOException("Unclosed quoted field.");
        if (field.length() > 0 || !row.isEmpty()) { row.add(field.toString()); rows.add(row); }
        return rows;
    }
}
