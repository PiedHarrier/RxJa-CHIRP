package ro.reflex.uvstudio;

import java.nio.charset.CharacterCodingException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/** Binary memory-channel layout used by RxJa Tools for F4HWN v5+ firmware. */
final class RxJaMemoryMap {
    static final int CHANNELS = 1024, LIST_COUNT = 24, NAME_LEN = 10;
    static final int CHAN_BASE = 0x0000, NAME_BASE = 0x4000, ATTR_BASE = 0x8000, LIST_BASE = 0x880E;
    static final int IMAGE_SIZE = 0x886E, BAND_EMPTY = 7;
    static final int[] STEPS = {2500,5000,6250,10000,12500,25000,8330,10,50,100,250,500,1000,1250,9000,15000,20000,30000,50000,100000,125000,200000,250000,500000};
    static final String[] MODES = {"FM", "NFM", "AM", "NAM", "USB"};
    static final double[] CTCSS = {67.0,69.3,71.9,74.4,77.0,79.7,82.5,85.4,88.5,91.5,94.8,97.4,100.0,103.5,107.2,110.9,114.8,118.8,123.0,127.3,131.8,136.5,141.3,146.2,151.4,156.7,159.8,162.2,165.5,167.9,171.3,173.8,177.3,179.9,183.5,186.2,189.9,192.8,196.6,199.5,203.5,206.5,210.7,218.1,225.7,229.1,233.6,241.8,250.3,254.1};
    static final int[] DTCS = {23,25,26,31,32,36,43,47,51,53,54,65,71,72,73,74,114,115,116,122,125,131,132,134,143,145,152,155,156,162,165,172,174,205,212,223,225,226,243,244,245,246,251,252,255,261,263,265,266,271,274,306,311,315,325,331,332,343,346,351,356,364,365,371,411,412,413,423,431,432,445,446,452,454,455,462,464,465,466,503,506,516,523,526,532,546,565,606,612,624,627,631,632,654,662,664,703,712,723,731,732,734,743,754};
    private static final int[] BAND_LOWER = {1800000,10800000,13700000,17400000,35000000,40000000,47000000};

    static final class Tone {
        String mode = ""; // "", "Tone", "DTCS"
        int value;
        String polarity = "N";
        Tone copy() { Tone t = new Tone(); t.mode=mode; t.value=value; t.polarity=polarity; return t; }
    }

    static final class Channel {
        int number;
        String name = "", comment = "", mode = "NFM", duplex = "";
        long frequencyHz = 145000000L, offsetHz;
        int stepHz = 12500, power, scanList, compander;
        Tone rxTone = new Tone(), txTone = new Tone();
        byte[] rawRecord;
        Channel copy() {
            Channel c = new Channel(); c.number=number; c.name=name; c.comment=comment; c.mode=mode; c.duplex=duplex;
            c.frequencyHz=frequencyHz; c.offsetHz=offsetHz; c.stepHz=stepHz; c.power=power; c.scanList=scanList; c.compander=compander;
            c.rxTone=rxTone.copy(); c.txTone=txTone.copy(); c.rawRecord=rawRecord==null?null:rawRecord.clone(); return c;
        }
    }

    static final class WriteBlock {
        final int address; final byte[] data;
        WriteBlock(int address, byte[] data) { this.address=address; this.data=data; }
    }

    private RxJaMemoryMap() {}

    static byte[] emptyImage() { byte[] b = new byte[IMAGE_SIZE]; Arrays.fill(b, (byte)0xFF); return b; }
    static int u8(byte[] b,int p) { return b[p]&255; }
    static long u32(byte[] b,int p) { return ((long)u8(b,p)) | ((long)u8(b,p+1)<<8) | ((long)u8(b,p+2)<<16) | ((long)u8(b,p+3)<<24); }
    static void put32(byte[] b,int p,long v) { for(int i=0;i<4;i++) b[p+i]=(byte)(v >>> (8*i)); }

    static boolean isEmpty(byte[] image,int index) {
        int a=ATTR_BASE+index*2, o=CHAN_BASE+index*16;
        long f=u32(image,o);
        return (u8(image,a)&7)==BAND_EMPTY || f==0 || f==0xFFFFFFFFL;
    }

    static String decodeName(byte[] bytes,int offset,int length) {
        return RxJaSjis.decodeName(bytes,offset,length);
    }

    static byte[] encodeName(String value) throws CharacterCodingException {
        RxJaSjis.Encoded encoded=RxJaSjis.encodeName(value,NAME_LEN);
        if(!encoded.unsupported.isEmpty() || encoded.truncated) throw new CharacterCodingException();
        byte[] out=new byte[NAME_LEN];
        System.arraycopy(encoded.bytes,0,out,0,encoded.bytes.length);
        return out;
    }

    static Channel decode(byte[] image,int index) {
        if(isEmpty(image,index)) return null;
        int o=CHAN_BASE+index*16, a=ATTR_BASE+index*2;
        Channel c=new Channel(); c.number=index+1; c.rawRecord=Arrays.copyOfRange(image,o,o+16);
        c.frequencyHz=u32(image,o)*10L; c.offsetHz=u32(image,o+4)*10L;
        int modulation=u8(image,o+11)>>>4, narrow=(u8(image,o+12)>>>1)&1, mi=modulation*2+narrow; if(mi==5)mi=4;
        c.mode=mi>=0&&mi<MODES.length?MODES[mi]:"FM";
        int dir=u8(image,o+11)&15; c.duplex=dir==1?"+":dir==2?"-":"";
        c.rxTone=decodeTone(u8(image,o+10)&15,u8(image,o+8)); c.txTone=decodeTone(u8(image,o+10)>>>4,u8(image,o+9));
        int si=u8(image,o+14); c.stepHz=si<STEPS.length?STEPS[si]:2500;
        c.power=(u8(image,o+12)>>>2)&7; c.scanList=u8(image,a+1)<=LIST_COUNT+1?u8(image,a+1):0; c.compander=(u8(image,a)>>>3)&3;
        c.name=decodeName(image,NAME_BASE+index*16,NAME_LEN); return c;
    }

    static List<Channel> decodeAll(byte[] image) {
        List<Channel> out=new ArrayList<>(); for(int i=0;i<CHANNELS;i++){Channel c=decode(image,i);if(c!=null)out.add(c);} return out;
    }

    private static Tone decodeTone(int flag,int code) {
        Tone t=new Tone();
        if(flag==1&&code<CTCSS.length){t.mode="Tone";t.value=(int)Math.round(CTCSS[code]*10);}
        else if((flag==2||flag==3)&&code<DTCS.length){t.mode="DTCS";t.value=DTCS[code];t.polarity=flag==3?"R":"N";}
        return t;
    }
    private static int[] encodeTone(Tone t) {
        if(t!=null&&"Tone".equals(t.mode)) for(int i=0;i<CTCSS.length;i++)if((int)Math.round(CTCSS[i]*10)==t.value)return new int[]{1,i};
        if(t!=null&&"DTCS".equals(t.mode))for(int i=0;i<DTCS.length;i++)if(DTCS[i]==t.value)return new int[]{"R".equals(t.polarity)?3:2,i};
        return new int[]{0,0};
    }
    private static int band(long hz) { long f=hz/10; for(int i=BAND_LOWER.length-1;i>=0;i--)if(f>=BAND_LOWER[i])return i; return 0; }

    static void encode(byte[] image,int index,Channel c) throws CharacterCodingException {
        int o=CHAN_BASE+index*16,n=NAME_BASE+index*16,a=ATTR_BASE+index*2;
        if(c==null){Arrays.fill(image,o,o+16,(byte)0xff);Arrays.fill(image,n,n+16,(byte)0);image[a]=(byte)BAND_EMPTY;image[a+1]=0;return;}
        byte[] rec=c.rawRecord!=null&&c.rawRecord.length==16?c.rawRecord.clone():Arrays.copyOfRange(image,o,o+16);
        if(c.rawRecord==null){rec[12]&=(byte)0x80;rec[13]&=(byte)0xF0;}
        put32(rec,0,Math.round(c.frequencyHz/10.0)); put32(rec,4,Math.round(c.offsetHz/10.0));
        int[] rx=encodeTone(c.rxTone), tx=encodeTone(c.txTone); rec[8]=(byte)rx[1];rec[9]=(byte)tx[1];rec[10]=(byte)((tx[0]<<4)|rx[0]);
        int mode=Arrays.asList(MODES).indexOf(c.mode);if(mode<0)mode=0;int modulation=mode>>1,narrow="USB".equals(c.mode)?1:mode&1;
        int dir="+".equals(c.duplex)?1:"-".equals(c.duplex)?2:0;rec[11]=(byte)((modulation<<4)|dir);
        rec[12]=(byte)((rec[12]&0xE1)|((c.power&7)<<2)|(narrow<<1));
        int step=4;for(int i=0;i<STEPS.length;i++)if(STEPS[i]==c.stepHz){step=i;break;}rec[14]=(byte)step;
        boolean emptySlot=isEmpty(image,index);
        System.arraycopy(rec,0,image,o,16);
        byte[] name=encodeName(c.name);
        if(emptySlot || !decodeName(image,n,NAME_LEN).equals(c.name)) {
            Arrays.fill(image,n,n+16,(byte)0);
            System.arraycopy(name,0,image,n,NAME_LEN);
        }
        int keep=emptySlot?0:(u8(image,a)&0xe0);image[a]=(byte)(keep|((c.compander&3)<<3)|band(c.frequencyHz));image[a+1]=(byte)c.scanList;
    }

    static byte[] buildImage(byte[] snapshot,List<Channel> channels) throws CharacterCodingException {
        byte[] out=snapshot.clone(); boolean[] used=new boolean[CHANNELS];
        for(Channel c:channels){if(c.number<1||c.number>CHANNELS)throw new IllegalArgumentException("Channel number out of range: "+c.number);int i=c.number-1;if(used[i])throw new IllegalArgumentException("Duplicate channel number: "+c.number);used[i]=true;encode(out,i,c);}
        for(int i=0;i<CHANNELS;i++)if(!used[i]&&!isEmpty(snapshot,i))encode(out,i,null);
        return out;
    }

    static List<WriteBlock> planWrites(byte[] from,byte[] to) {
        int[][] regions={{NAME_BASE,CHANNELS*16},{CHAN_BASE,CHANNELS*16},{LIST_BASE,LIST_COUNT*4},{ATTR_BASE,CHANNELS*2}};
        List<WriteBlock> out=new ArrayList<>();
        for(int[] region:regions){int start=region[0],end=start+region[1],runStart=-1,runLen=0;
            for(int p=start;p<end;p+=8){boolean changed=false;for(int k=0;k<8;k++)if(from[p+k]!=to[p+k]){changed=true;break;}
                boolean can=changed&&runStart>=0&&runStart+runLen==p&&runLen+8<=128&&(runStart>>>12)==(p>>>12);
                if(can)runLen+=8;else{if(runStart>=0)out.add(new WriteBlock(runStart,Arrays.copyOfRange(to,runStart,runStart+runLen)));runStart=changed?p:-1;runLen=changed?8:0;}
            }
            if(runStart>=0)out.add(new WriteBlock(runStart,Arrays.copyOfRange(to,runStart,runStart+runLen)));
        }
        return out;
    }
}
