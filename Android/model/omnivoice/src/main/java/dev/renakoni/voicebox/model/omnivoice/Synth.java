package dev.renakoni.voicebox.model.omnivoice;

import java.io.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;

final class Synth implements AutoCloseable {
    private static final int FRAMES_PER_SECOND = 25;
    static final class CapacityException extends IllegalArgumentException {
        final double maxSeconds;

        CapacityException(int frames) {
            maxSeconds = (double) frames / FRAMES_PER_SECOND;
        }
    }
    private static native long open(String root,int bucket,String route,String libs);
    private static native void close(long handle);
    private static native float[] generate(long handle, int[] ids, int[] ref, int frames, float rms, int seed,
                                           int steps, float guidanceScale, float positionTemperature,
                                           boolean postprocessOutput, String noise);
    private static native int[] encode(String root,float[] pcm,int rate,float[] rms);
    final Frontend frontend;
    private final File root, encoders, shared;
    private final String route;
    private int bucket;
    private long handle;
    int[] codes={};
    float rms=-1;
    String transcript="";

    Synth(File root, File encoders, File shared, File bridge, String route) throws Exception {
        this.root = root;
        this.encoders = encoders;
        this.shared = shared;
        this.route = route;
        System.load(new File(shared, "libonnxruntime-qnn.so").getAbsolutePath());
        System.load(new File(bridge, "libQnnGpu.so").getAbsolutePath());
        if ("htp".equals(route)) {
            for (String name : new String[]{"libQnnSystem.so", "libQnnHtpV75Stub.so", "libQnnHtpPrepare.so", "libQnnHtp.so"})
                System.load(new File(shared, name).getAbsolutePath());
        }
        frontend=new Frontend(root);
        System.load(new File(bridge,"libvoicebox_omnivoice.so").getAbsolutePath());
    }
    void reference(File wav,String text) throws Exception {
        transcript=text.trim();
        if(transcript.isEmpty()) throw new IllegalArgumentException("Reference transcript is empty");
        if(";:,.!?…)]}\"'“”‘’；：，。！？、）】".indexOf(transcript.charAt(transcript.length()-1))<0)
            transcript+=transcript.matches("(?s).*[一-鿿].*")?"。":".";
        byte[] raw=Files.readAllBytes(wav.toPath());
        MessageDigest hash=MessageDigest.getInstance("SHA-256");
        hash.update("reference-v2".getBytes(StandardCharsets.UTF_8));
        for(String model:new String[]{"acoustic_encoder","semantic_encoder","quantizer_encoder"}) {
            File graph=new File(encoders,"codec/"+model+".onnx");
            hash.update(ByteBuffer.allocate(16).putLong(graph.length()).putLong(graph.lastModified()).array());
        }
        StringBuilder hex=new StringBuilder();
        for(byte v:hash.digest(raw)) hex.append(String.format(Locale.ROOT,"%02x",v&255));
        Path cache=new File(root,"voices/"+hex+".bin").toPath();
        if(Files.isRegularFile(cache) && System.getenv("OMNI_REFERENCE_TRACE")==null) {
            try(DataInputStream in=new DataInputStream(new BufferedInputStream(Files.newInputStream(cache)))) {
                rms=in.readFloat(); int length=in.readInt();
                if(length<=0 || length%8!=0 || 8L+4L*length!=Files.size(cache)) throw new IOException("Invalid cached voice");
                codes=new int[length];
                for(int i=0;i<length;i++) codes[i]=in.readInt();
            }
            return;
        }
        ByteBuffer b=ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        if(b.getInt()!=0x46464952 || b.getInt(8)!=0x45564157) throw new IOException("Expected RIFF WAVE");
        int format=0,channels=0,rate=0,bits=0,offset=-1,size=0;
        for(int p=12;p<=raw.length-8;) {
            int tag=b.getInt(p),len=b.getInt(p+4);
            if(len<0 || (long)p+8+len>raw.length) throw new IOException("Invalid WAV chunk");
            if(tag==0x20746d66 && len>=16) {
                format=b.getShort(p+8);channels=b.getShort(p+10);rate=b.getInt(p+12);bits=b.getShort(p+22);
                if(format==0xfffe-65536 && len>=40) format=b.getShort(p+32);
            }
            if(tag==0x61746164){offset=p+8;size=len;}
            p+=8+len+(len&1);
        }
        if(offset<0 || channels<1 || rate<=0 || !(format==3&&bits==32 || format==1&&(bits==16||bits==24||bits==32)))
            throw new IOException("Expected PCM16/24/32 or float32 WAV");
        float[] mono=new float[size/(bits/8)/channels];
        b.position(offset);
        for(int i=0;i<mono.length;i++) {
            double sum=0;
            for(int j=0;j<channels;j++) {
                if(format==3) sum+=b.getFloat();
                else if(bits==16) sum+=b.getShort()/32768.;
                else if(bits==32) sum+=b.getInt()/2147483648.;
                else sum+=((b.get()&255) | ((b.get()&255)<<8) | (b.get()<<16))/8388608.;
            }
            mono[i]=(float)(sum/channels);
        }
        float[] volume={0};
        codes=encode(encoders.getAbsolutePath(),mono,rate,volume);rms=volume[0];
        Files.createDirectories(cache.getParent());
        Path tmp=Files.createTempFile(cache.getParent(),"voice-",".tmp");
        try {
            try(DataOutputStream out=new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(tmp)))) {
                out.writeFloat(rms);out.writeInt(codes.length);
                for(int v:codes) out.writeInt(v);
            }
            Files.move(tmp,cache,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(tmp); }
    }
    float[] sentence(String text,String lang,int seed,OmniSynthesisOptions options,Runnable onReady) {
        int[] ids=frontend.ids(text,transcript,lang,options.getInstruction().forText(text));
        int refFrames=codes.length/8;
        Double duration=options.getDuration();
        int frames=duration == null ? frontend.duration(text,transcript,refFrames,options.getSpeed())
                : Math.max(1,(int)(duration*FRAMES_PER_SECOND));
        int prefix=ids.length+refFrames;
        int chosen=Integer.MAX_VALUE;
        int maxFrames=0;
        File[] dirs=root.listFiles();
        if(dirs!=null) for(File dir:dirs) if(dir.isDirectory() && dir.getName().matches("b[0-9]+")) {
            int n=Integer.parseInt(dir.getName().substring(1));
            int capacity=(n-prefix)/2;
            File layout=new File(dir,route.equals("htp") && new File(dir,"lanes.txt").isFile()?"lanes.txt":"partition.txt");
            if(layout.isFile()) {
                try {
                    String spec=new String(Files.readAllBytes(layout.toPath()),StandardCharsets.UTF_8).trim();
                    int split=Integer.parseInt(spec.split("\\s+")[0]);
                    capacity=Math.min(capacity,Math.min(split-prefix,n-split));
                } catch(IOException ex) {throw new IllegalStateException(ex);}
            }
            maxFrames=Math.max(maxFrames,capacity);
            if(frames<=capacity && n<chosen) chosen=n;
        }
        if(chosen==Integer.MAX_VALUE) throw new CapacityException(maxFrames);
        if(handle==0||chosen!=bucket){
            close(); handle=open(root.getAbsolutePath(),chosen,route,shared.getAbsolutePath()); bucket=chosen;
        }
        onReady.run();
        return generate(handle, ids, codes, frames, rms, seed,
            options.getSteps(), options.getGuidanceScale(), options.getPositionTemperature(), options.getPostprocessOutput(), null);
    }
    void clearReference() {
        transcript = "";
        codes = new int[0];
        rms = -1;
    }
    static void wav(File file,byte[] pcm) throws IOException {
        ByteBuffer h=ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
        h.putInt(0x46464952).putInt(pcm.length+36).putInt(0x45564157).putInt(0x20746d66).putInt(16);
        h.putShort((short)1).putShort((short)1).putInt(24000).putInt(48000).putShort((short)2).putShort((short)16);
        h.putInt(0x61746164).putInt(pcm.length);
        try(OutputStream o=new BufferedOutputStream(new FileOutputStream(file))){o.write(h.array());o.write(pcm);}
    }
    static byte[] pcm(float[] signal) {
        ByteBuffer data=ByteBuffer.allocate(2*signal.length).order(ByteOrder.LITTLE_ENDIAN);
        for(float f:signal) data.putShort((short)Math.max(-32768,Math.min(32767,Math.round(f*32768))));
        return data.array();
    }
    public void close(){ if(handle!=0) { close(handle); handle=0; } }
}
