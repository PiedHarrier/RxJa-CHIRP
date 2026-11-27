package ro.reflex.uvstudio;

import android.app.AlertDialog;
import android.text.InputType;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.HashSet;
import java.util.Set;
import java.nio.charset.StandardCharsets;
import java.nio.charset.Charset;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import org.json.JSONArray;
import org.json.JSONObject;

/** RxJa v2+ broadcast-FM station editor, using the documented 0xD000/0xE000 EEPROM map. */
final class FmStationsScreen extends ToolScreen {
    private static final int COUNT=100, HDR=0xD000, FREQ=0xD008, NAME=0xE000, NAME_LEN=20;
    private static final int IMAGE_SIZE=0x2000, MAGIC=0x314D4652;
    private final java.util.TreeMap<Integer, Station> stations = new java.util.TreeMap<>();
    private byte[] snapshot;
    private LinearLayout list;
    private TextView summary;

    private static final class Station {
        int number, x10; String name;
        Station(int n,int f,String s){number=n;x10=f;name=s==null?"":s;}
    }
    private static final class ReadResult {
        final byte[] image; final List<Station> stations; final String version;
        ReadResult(byte[] i,List<Station> s,String v){image=i;stations=s;version=v;}
    }
    private static final class WriteResult {
        final byte[] image, backup; final int writes;
        WriteResult(byte[] i,byte[] b,int w){image=i;backup=b;writes=w;}
    }
    private static final class Write {
        int address; byte[] data;
        Write(int a,byte[] d){address=a;data=d;}
    }

    FmStationsScreen(MainActivity app, RadioLink link) {
        super(app,link,"FM radio stations · RxJa","Manage up to 100 broadcast-FM presets (64.0–108.0 MHz, 0.1 MHz steps). Requires RxJa v2.0.0 or later.");
    }

    @Override protected void build() {
        LinearLayout card=plain();
        summary=Ui.body(app,"Read FM stations from the radio to begin."); card.addView(summary);
        LinearLayout row=Ui.row(app); row.setPadding(0,dp(8),0,0); card.addView(row);
        rowButton(row,"Read radio",1,v->read()); rowButton(row,"Write + verify",2,v->confirmWrite());
        LinearLayout row2=Ui.row(app); row2.setPadding(0,dp(8),0,0); card.addView(row2);
        rowButton(row2,"Add station",0,v->edit(-1)); rowButton(row2,"Import CSV",0,v->importCsv());
        LinearLayout row3=Ui.row(app);row3.setPadding(0,dp(8),0,0);card.addView(row3);
        rowButton(row3,"Prefecture preset",3,v->loadPrefecturePreset());rowButton(row3,"Export CSV",3,v->exportCsv());
        list=new LinearLayout(app); list.setOrientation(LinearLayout.VERTICAL); column.addView(list);
        note("RxJa FM station storage: header 0xD000, 100 frequencies at 0xD008, and 100 Shift_JIS names (20 bytes each) at 0xE000. Writes are ordered names → frequencies → header and verified before reboot.");
    }

    private ReadResult readRadio(Worker.Progress progress) throws Exception {
        app.radio.deviceInfo(2000); // RxJa Tools' 0x0514 hello latches the EEPROM transfer timestamp
        Radio.RxJaInfo info=app.radio.rxjaInfo(1800);
        if(info==null || !info.hasFmStations()) throw new Exception("FM station editor requires RxJa v2.0.0 or later (0x0748 FM capability flag not found).");
        String version=info.version;
        byte[] header=app.radio.readEeprom(HDR,8,progress);
        byte[] freq=app.radio.readEeprom(FREQ,COUNT*2,progress);
        byte[] names=app.radio.readEeprom(NAME,COUNT*NAME_LEN,progress);
        byte[] image=new byte[IMAGE_SIZE]; Arrays.fill(image,(byte)0xFF);
        System.arraycopy(header,0,image,0,8); System.arraycopy(freq,0,image,8,freq.length);
        System.arraycopy(names,0,image,NAME-HDR,names.length);
        List<Station> decoded=new ArrayList<>();
        for(int i=0;i<COUNT;i++){
            int f=UvProtocol.u16(image,8+i*2);
            if(f<640||f>1080)continue;
            int o=NAME-HDR+i*NAME_LEN;
            decoded.add(new Station(i,f,RxJaSjis.decodeName(image,o,NAME_LEN)));
        }
        return new ReadResult(image,decoded,version);
    }

    private void read(){
        withRadio("rxja-fm-read",p->readRadio(p),(r,e)->{
            if(e!=null)return; snapshot=r.image; stations.clear(); for(Station st:r.stations)stations.put(st.number,st);
            render(); finishProgress("Read "+stations.size()+" FM stations from RxJa "+r.version,Ui.OK);
        });
    }

    private void render(){
        list.removeAllViews(); summary.setText(stations.size()+" / 100 FM stations · RxJa v2+ · 64.0–108.0 MHz");
        if(stations.isEmpty()){list.addView(Ui.body(app,"No FM stations. Tap Add station to create one."));return;}
        for(Station st:stations.values()){
            LinearLayout row=Ui.row(app); row.setPadding(dp(10),dp(8),dp(10),dp(8));
            row.setBackground(Ui.rounded(Ui.CARD,dp(10),Ui.LINE,1));
            LinearLayout.LayoutParams lp=Ui.matchWrap();lp.bottomMargin=dp(6);row.setLayoutParams(lp);
            TextView no=Ui.text(app,String.format(Locale.US,"FM%02d",st.number),12,Ui.ACCENT,true); row.addView(no);
            TextView detail=Ui.text(app,String.format(Locale.US,"%.1f MHz  ·  %s",st.x10/10.0,st.name),13,Ui.TEXT,true);
            LinearLayout.LayoutParams dp=new LinearLayout.LayoutParams(0,android.view.ViewGroup.LayoutParams.WRAP_CONTENT,1);dp.leftMargin=dp(10);row.addView(detail,dp);
            TextView del=Ui.text(app,"EDIT",11,Ui.ACCENT,true);row.addView(del); row.setOnClickListener(v->edit(st.number)); list.addView(row);
        }
    }

    private void edit(int number){
        if(number<0){number=0;while(number<COUNT&&stations.containsKey(number))number++;if(number>=COUNT){app.toast("All 100 FM slots are occupied.");return;}}
        final int slot=number; Station old=stations.get(slot);
        LinearLayout form=Ui.column(app,dp(8)); form.setPadding(dp(8),dp(8),dp(8),dp(8));
        EditText frequency=new EditText(app);frequency.setSingleLine(true);frequency.setInputType(InputType.TYPE_CLASS_NUMBER|InputType.TYPE_NUMBER_FLAG_DECIMAL);frequency.setHint("Frequency MHz (64.0–108.0)");frequency.setText(old==null?"":String.format(Locale.US,"%.1f",old.x10/10.0));form.addView(frequency);
        EditText name=new EditText(app);name.setSingleLine(true);name.setHint("Station name (up to 20 Shift_JIS bytes)");name.setText(old==null?"":old.name);form.addView(name);
        AlertDialog.Builder b=new AlertDialog.Builder(app).setTitle(String.format(Locale.US,"FM%02d",slot)).setView(form).setNegativeButton("Cancel",null);
        if(old!=null)b.setNeutralButton("Delete",(d,w)->{stations.remove(slot);render();});
        b.setPositiveButton("Save",(d,w)->{
            try{
                double mhz=Double.parseDouble(frequency.getText().toString().trim());int x10=(int)Math.round(mhz*10);
                if(x10<640||x10>1080||Math.abs(mhz*10-x10)>0.0001)throw new Exception("Frequency must be 64.0–108.0 MHz in 0.1 MHz steps.");
                RxJaSjis.Encoded enc=RxJaSjis.encodeName(name.getText().toString(),NAME_LEN);
                if(!enc.unsupported.isEmpty()||enc.truncated)throw new Exception("Name contains unsupported characters or exceeds 20 Shift_JIS bytes.");
                stations.put(slot,new Station(slot,x10,enc.text));render();
            }catch(Exception ex){app.toast("Invalid station: "+ex.getMessage());}
        }).show();
    }

    private byte[] target(byte[] base){
        byte[] out=base.clone();
        // Frequencies are empty by default; preserve the existing table header until last.
        for(int i=0;i<COUNT;i++){
            Station st=stations.get(i);int f=st==null?0xFFFF:st.x10;int o=8+i*2;
            out[o]=(byte)f;out[o+1]=(byte)(f>>8);
            int n=NAME-HDR+i*NAME_LEN;Arrays.fill(out,n,n+NAME_LEN,(byte)0);
            if(st!=null){RxJaSjis.Encoded e=RxJaSjis.encodeName(st.name,NAME_LEN);System.arraycopy(e.bytes,0,out,n,e.bytes.length);}
        }
        out[0]='R';out[1]='F';out[2]='M';out[3]='1';out[4]=100;out[5]=0;out[6]=(byte)0xFE;out[7]=(byte)0xFF;
        return out;
    }

    private List<Write> plan(byte[] from,byte[] to){
        List<Write> result=new ArrayList<>();
        int[][] regions={{NAME-HDR,COUNT*NAME_LEN},{8,COUNT*2},{0,8}};
        for(int[] r:regions){int end=r[0]+((r[1]+7)/8)*8;Write run=null;
            for(int o=r[0];o<end;o+=8){boolean changed=false;for(int k=0;k<8;k++)if(from[o+k]!=to[o+k]){changed=true;break;}
                int address=HDR+o;boolean join=changed&&run!=null&&run.address+run.data.length==address&&run.data.length+8<=128&&(run.address>>12)==(address>>12);
                if(join){byte[] n=Arrays.copyOf(run.data,run.data.length+8);System.arraycopy(to,o,n,n.length-8,8);run.data=n;}
                else{if(run!=null)result.add(run);run=changed?new Write(address,Arrays.copyOfRange(to,o,o+8)):null;}
            }if(run!=null)result.add(run);
        }return result;
    }

    private void confirmWrite(){
        if(snapshot==null){app.toast("Read the radio before editing and writing FM stations.");return;}
        new AlertDialog.Builder(app).setTitle("Write FM stations?").setMessage("The app will read the table again, save a backup, write only changed blocks (names first, header last), read them back, and reboot. Continue?").setNegativeButton("Cancel",null).setPositiveButton("Write",(d,w)->write()).show();
    }
    private void write(){
        withRadio("rxja-fm-write",p->{
            ReadResult fresh=readRadio(p);
            if(snapshot!=null && !Arrays.equals(snapshot,fresh.image))
                throw new Exception("FM stations changed on the radio since the last read. Read radio again, then reapply your edits before writing.");
            byte[] to=target(fresh.image);List<Write> writes=plan(fresh.image,to);
            if(writes.isEmpty())return new WriteResult(fresh.image,fresh.image,0);
            int total=0;for(Write x:writes)total+=x.data.length;int done=0;
            for(Write x:writes){app.radio.writeEeprom(x.address,x.data,p);done+=x.data.length;p.publish(done*50/total,"Writing FM station table");}
            done=0;for(Write x:writes){byte[] got=app.radio.readEeprom(x.address,x.data.length,p);if(!Arrays.equals(got,x.data))throw new IOException(String.format(Locale.US,"FM verification failed at 0x%04X",x.address));done+=x.data.length;p.publish(50+done*50/total,"Verifying FM station table");}
            app.radio.reboot();
            return new WriteResult(to,fresh.image,writes.size());
        },(r,e)->{
            if(e!=null)return;
            if(r.writes>0) app.saveFile("uvk1-fm-backup.bin",r.backup);
            snapshot=r.image;render();finishProgress(r.writes==0?"FM table already matches the editor.":"FM stations written and verified; radio restarted.",Ui.OK);
        });
    }

    private void loadPrefecturePreset(){
        try(java.io.InputStream in=app.getAssets().open("presets/fm-jp.json");java.io.ByteArrayOutputStream out=new java.io.ByteArrayOutputStream()){
            byte[] b=new byte[8192];int n;while((n=in.read(b))>0)out.write(b,0,n);
            JSONObject doc=new JSONObject(new String(out.toByteArray(),StandardCharsets.UTF_8));
            if(!"rxja-fm-presets".equals(doc.optString("format")))throw new Exception("Unknown FM preset format");
            JSONObject prefs=doc.getJSONObject("prefectures");JSONArray keys=prefs.names();
            if(keys==null||keys.length()==0)throw new Exception("No prefecture data");
            String[] labels=new String[keys.length()];
            for(int i=0;i<keys.length();i++){JSONObject pref=prefs.getJSONObject(keys.getString(i));labels[i]=keys.getString(i)+"  "+pref.optString("name")+" ("+pref.optJSONArray("stations").length()+")";}
            new AlertDialog.Builder(app).setTitle("Select prefecture FM preset").setItems(labels,(d,w)->{
                try{JSONObject pref=prefs.getJSONObject(keys.getString(w));JSONArray items=pref.getJSONArray("stations");
                    Set<Integer> usedNo=new HashSet<>(stations.keySet());Set<Integer> usedFreq=new HashSet<>();for(Station st:stations.values())usedFreq.add(st.x10);
                    int added=0,skipped=0,full=0;
                    for(int i=0;i<items.length();i++){JSONObject item=items.getJSONObject(i);int f=(int)Math.round(item.getDouble("mhz")*10);if(f<640||f>1080){skipped++;continue;}if(usedFreq.contains(f)){skipped++;continue;}
                        int slot=0;while(slot<COUNT&&usedNo.contains(slot))slot++;if(slot>=COUNT){full++;continue;}
                        RxJaSjis.Encoded enc=RxJaSjis.encodeName(item.optString("name"),NAME_LEN);if(!enc.unsupported.isEmpty()||enc.truncated){skipped++;continue;}
                        stations.put(slot,new Station(slot,f,enc.text));usedNo.add(slot);usedFreq.add(f);added++;
                    }
                    render();app.toast("Preset "+pref.optString("name")+": "+added+" added, "+skipped+" skipped, "+full+" no free slot.");
                }catch(Exception e){app.toast("Preset failed: "+e.getMessage());}
            }).show();
        }catch(Exception e){app.toast("Could not load FM presets: "+e.getMessage());}
    }

    private void importCsv(){
        app.pickFile("text/*",new String[]{"text/csv","application/csv","*/*"},(name,bytes)->{
            if(bytes==null)return;
            try{
                String text;
                try{text=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString().replaceFirst("^\\uFEFF","");}
                catch(Exception ex){text=new String(bytes,Charset.forName("Shift_JIS"));}
                List<List<String>> rows=parseCsvRows(text);if(rows.isEmpty())throw new Exception("CSV is empty");
                java.util.Map<String,Integer> cols=new java.util.HashMap<>();for(int i=0;i<rows.get(0).size();i++)cols.put(rows.get(0).get(i).trim().toLowerCase(Locale.ROOT),i);
                if(!cols.containsKey("frequency")||!cols.containsKey("name"))throw new Exception("CSV needs No, Frequency, Name columns");
                List<Station> parsed=new ArrayList<>();Set<Integer> noSet=new HashSet<>(),freqSet=new HashSet<>();int next=0;
                for(int r=1;r<rows.size();r++){List<String> row=rows.get(r);String rawNo=cell(row,cols,"no");if(rawNo.isEmpty())rawNo=cell(row,cols,"number");int no;
                    if(rawNo.isEmpty()){while(noSet.contains(next)&&next<COUNT)next++;no=next++;}
                    else{String v=rawNo.toUpperCase(Locale.ROOT).replace("FM","").trim();no=Integer.parseInt(v);}
                    if(no<0||no>=COUNT||!noSet.add(no))throw new Exception("Invalid or duplicate station number at row "+(r+1));
                    double mhz=Double.parseDouble(cell(row,cols,"frequency").trim());int f=(int)Math.round(mhz*10);
                    if(f<640||f>1080||Math.abs(mhz*10-f)>0.0001||!freqSet.add(f))throw new Exception("Invalid or duplicate frequency at row "+(r+1));
                    RxJaSjis.Encoded enc=RxJaSjis.encodeName(cell(row,cols,"name"),NAME_LEN);if(!enc.unsupported.isEmpty()||enc.truncated)throw new Exception("Unsupported/too-long Shift_JIS name at row "+(r+1));
                    parsed.add(new Station(no,f,enc.text));
                }
                new AlertDialog.Builder(app).setTitle("Import FM CSV?").setMessage(parsed.size()+" stations will replace the current local FM table. The radio is not changed until Write + verify.")
                        .setNegativeButton("Cancel",null).setPositiveButton("Replace",(d,w)->{stations.clear();for(Station st:parsed)stations.put(st.number,st);render();app.toast("Imported "+parsed.size()+" FM stations.");}).show();
            }catch(Exception e){app.toast("FM CSV import failed: "+e.getMessage());}
        });
    }

    private static String cell(List<String> row,java.util.Map<String,Integer> cols,String key){Integer i=cols.get(key);return i==null||i<0||i>=row.size()?"":row.get(i).trim();}
    private static List<List<String>> parseCsvRows(String text)throws IOException{
        List<List<String>> rows=new ArrayList<>();List<String> row=new ArrayList<>();StringBuilder field=new StringBuilder();boolean quoted=false;
        for(int i=0;i<text.length();i++){char c=text.charAt(i);if(quoted){if(c=='"'){if(i+1<text.length()&&text.charAt(i+1)=='"'){field.append('"');i++;}else quoted=false;}else field.append(c);}
            else if(c=='"')quoted=true;else if(c==','){row.add(field.toString());field.setLength(0);}else if(c=='\n'||c=='\r'){if(c=='\r'&&i+1<text.length()&&text.charAt(i+1)=='\n')i++;row.add(field.toString());field.setLength(0);if(!(row.size()==1&&row.get(0).isEmpty()))rows.add(row);row=new ArrayList<>();}else field.append(c);}
        if(quoted)throw new IOException("Unclosed quoted field");if(field.length()>0||!row.isEmpty()){row.add(field.toString());rows.add(row);}return rows;
    }

    private void exportCsv(){
        StringBuilder csv=new StringBuilder("\uFEFFNo,Frequency,Name\r\n");
        for(Station st:stations.values())csv.append(String.format(Locale.US,"%02d,%.1f,\"%s\"\r\n",st.number,st.x10/10.0,st.name.replace("\"","\"\"")));
        app.saveFile("uvk1-fm-stations.csv",csv.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
}
