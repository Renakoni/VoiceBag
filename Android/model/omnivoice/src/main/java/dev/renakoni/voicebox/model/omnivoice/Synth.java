package dev.renakoni.voicebox.model.omnivoice;

import java.io.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.text.BreakIterator;
import java.util.*;
import java.util.function.BiConsumer;

final class Synth implements AutoCloseable {
    private static final int FRAMES_PER_SECOND = 25;
    private static final int PCM_BYTES_PER_SECOND = 24_000 * 2;
    private static final int EDGE_PADDING_BYTES = 2400 * 2;

    static final class Output {
        final byte[] pcm;
        final int bucket, parts;

        Output(byte[] pcm, int bucket, int parts) {
            this.pcm = pcm;
            this.bucket = bucket;
            this.parts = parts;
        }
    }
    static final class SplitFailure extends IllegalArgumentException {}
    static final class HtpFailure extends IllegalStateException {
        HtpFailure(String message) { super(message); }
    }

    static final class GpuFailure extends IllegalStateException {
        GpuFailure(String message) { super(message); }
    }

    private static native long open(String root, int bucket, int split, int gpuLayers,
                                    String gpu, String htp, String htpCache);
    private static native void close(long handle);
    private static native float[] generate(long handle, int[] ids, int[] ref, int frames, float rms, int seed,
                                           int steps, float guidanceScale, float positionTemperature,
                                           boolean postprocessOutput);
    private static native int[] encode(String root,float[] pcm,int rate,int maxFrames,float[] rms);
    private final Frontend frontend;
    private final File root, encoders, gpu;
    private final List<Bucket> buckets = new ArrayList<>();
    private int bucket;
    private boolean htpLoaded;
    private long handle;
    private int[] codes={};
    private float rms=-1;
    private String transcript="";

    Synth(File root, File encoders, File shared, File bridge) throws Exception {
        this.root = root;
        this.encoders = encoders;
        this.gpu = new File(bridge, "libQnnGpu.so");
        System.load(new File(shared, "libonnxruntime-qnn.so").getAbsolutePath());
        frontend=new Frontend(root);
        System.load(new File(bridge,"libvoicebox_omnivoice.so").getAbsolutePath());
        File[] dirs = root.listFiles();
        if (dirs != null) for (File dir : dirs) {
            if (dir.isDirectory() && dir.getName().matches("b[0-9]+")) buckets.add(new Bucket(dir));
        }
        if (buckets.isEmpty()) throw new IOException("Missing OmniVoice model buckets");
        buckets.sort(Comparator.comparingInt(item -> item.size));
    }

    private static final class Bucket {
        final int size, split, gpuLayers;

        Bucket(File directory) throws IOException {
            size = Integer.parseInt(directory.getName().substring(1));
            File layout = new File(directory, "lanes.txt");
            if (layout.isFile()) {
                String[] fields = new String(Files.readAllBytes(layout.toPath()), StandardCharsets.UTF_8).trim().split("\\s+");
                if (fields.length != 2) throw new IOException("Invalid OmniVoice lane layout");
                split = Integer.parseInt(fields[0]);
                gpuLayers = Integer.parseInt(fields[1]);
                if (split <= 0 || split >= size || gpuLayers <= 0 || gpuLayers > 28 || gpuLayers % 4 != 0)
                    throw new IOException("Invalid OmniVoice lane layout");
            } else {
                split = 0;
                gpuLayers = 0;
            }
        }

        int capacity(int prefix, boolean htp) {
            return htp && split != 0 ? Math.min(split - prefix, size - split) : (size - prefix) / 2;
        }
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
        if (Files.isRegularFile(cache) && readReferenceCache(cache)) {
            return;
        }
        ByteBuffer b=ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        if(raw.length<12 || b.getInt()!=0x46464952 || b.getInt(8)!=0x45564157) throw new IOException("Expected RIFF WAVE");
        int format=0,channels=0,rate=0,bits=0,offset=-1,size=0;
        for(int p=12;p<=raw.length-8;) {
            int tag=b.getInt(p),len=b.getInt(p+4);
            long end=(long)p+8+len;
            if(len<0 || end>raw.length) throw new IOException("Invalid WAV chunk");
            if(tag==0x20746d66 && len>=16) {
                format=b.getShort(p+8);channels=b.getShort(p+10);rate=b.getInt(p+12);bits=b.getShort(p+22);
                if(format==0xfffe-65536 && len>=40) format=b.getShort(p+32);
            }
            if(tag==0x61746164){offset=p+8;size=len;}
            p=(int)Math.min(raw.length,end+(len&1));
        }
        if(offset<0 || channels<1 || rate<=0 || !(format==3&&bits==32 || format==1&&(bits==16||bits==24||bits==32)))
            throw new IOException("Expected PCM16/24/32 or float32 WAV");
        if (size == 0 || size % (channels * (bits / 8)) != 0) throw new IOException("Invalid WAV frame alignment");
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
            if (!Float.isFinite(mono[i])) throw new IOException("Non-finite WAV sample");
        }
        float[] volume={0};
        // A request needs at least one text token and one target frame in each branch.
        int maxReferenceFrames = buckets.get(buckets.size() - 1).size - 3;
        codes=encode(encoders.getAbsolutePath(),mono,rate,maxReferenceFrames,volume);rms=volume[0];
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
    private boolean readReferenceCache(Path cache) {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(cache)))) {
            float volume = in.readFloat();
            int length = in.readInt();
            if (!Float.isFinite(volume) || volume <= 0 || length <= 0 || length % 8 != 0 ||
                    8L + 4L * length != Files.size(cache)) return false;
            int[] cached = new int[length];
            for (int i = 0; i < length; ++i) {
                cached[i] = in.readInt();
                if (cached[i] < 0 || cached[i] >= 1024) return false;
            }
            codes = cached;
            rms = volume;
            return true;
        } catch (IOException ignored) {
            return false;
        }
    }

    Output synthesize(String text, String lang, int seed, OmniSynthesisOptions options, OmniHtp htp,
                      Runnable checkCancelled, BiConsumer<Integer, Integer> onPart) {
        text = text.trim();
        String instruction = options.getInstruction().forText(text);
        int refFrames=codes.length/8;
        Double duration=options.getDuration();
        int frames=duration == null ? frontend.duration(text,transcript,refFrames,options.getSpeed())
                : Math.max(1,(int)(duration*FRAMES_PER_SECOND));
        if ((long) frames * (PCM_BYTES_PER_SECOND / FRAMES_PER_SECOND) > Integer.MAX_VALUE - 44)
            throw new IllegalArgumentException("Requested audio exceeds the WAV size limit");
        boolean accelerated = htp != null;
        Bucket largest = buckets.get(buckets.size() - 1);
        if (frames <= largest.capacity(refFrames, accelerated)) {
            int[] ids = frontend.ids(text, transcript, lang, instruction);
            for (Bucket candidate : buckets) {
                if (frames <= candidate.capacity(ids.length + refFrames, accelerated)) {
                    checkCancelled.run();
                    openBucket(candidate, htp);
                    checkCancelled.run();
                    onPart.accept(0, 1);
                    return new Output(pcm(generatePart(ids, frames, seed, options)), candidate.size, 1);
                }
            }
        }

        // The exported parallel layout keeps the HTP conditional and GPU prefix graphs small.
        Bucket chosen = buckets.stream().filter(candidate -> candidate.split != 0).findFirst().orElse(largest);
        List<Part> parts = split(text, lang, instruction, frames, chosen, accelerated, checkCancelled);
        if (parts == null && chosen != largest) {
            chosen = largest;
            parts = split(text, lang, instruction, frames, chosen, accelerated, checkCancelled);
        }
        if (parts == null) throw new SplitFailure();

        checkCancelled.run();
        openBucket(chosen, htp);
        ByteArrayOutputStream result = new ByteArrayOutputStream();
        for (int i = 0; i < parts.size(); i++) {
            checkCancelled.run();
            onPart.accept(i, parts.size());
            Part part = parts.get(i);
            byte[] audio = pcm(generatePart(part.ids, part.frames, seed + i, options));
            int from = i == 0 ? 0 : EDGE_PADDING_BYTES;
            int to = audio.length;
            // Automatic speech keeps a short gap. A fixed duration gets padding only at the outer edges.
            if (duration != null && i < parts.size() - 1) to -= EDGE_PADDING_BYTES;
            result.write(audio, from, to - from);
        }
        return new Output(result.toByteArray(), chosen.size, parts.size());
    }

    private static final class Part {
        final int[] ids;
        final int end, frames;

        Part(int[] ids, int end, int frames) {
            this.ids = ids;
            this.end = end;
            this.frames = frames;
        }
    }

    private List<Part> split(String text, String lang, String instruction, int frames, Bucket chosen,
                             boolean htp, Runnable checkCancelled) {
        double totalWeight = frontend.weight(text);
        if (totalWeight <= 0) return null;
        int refFrames = codes.length / 8;
        int maxFrames = chosen.capacity(refFrames, htp);
        BreakIterator lines = BreakIterator.getLineInstance(Locale.ROOT);
        BreakIterator[] boundaries = {BreakIterator.getSentenceInstance(Locale.ROOT),
            lines, BreakIterator.getCharacterInstance(Locale.ROOT)};
        for (BreakIterator boundary : boundaries) boundary.setText(text);
        List<Part> parts = new ArrayList<>();
        double coveredWeight = 0;
        int start = 0, assigned = 0;
        while (start < text.length()) {
            checkCancelled.run();
            Part best = null;
            for (BreakIterator boundary : boundaries) {
                Part pause = null;
                for (int end = boundary.following(start); end != BreakIterator.DONE; end = boundary.next()) {
                    String part = text.substring(start, end);
                    int target = end == text.length() ? frames : Math.min(frames - 1,
                        (int) Math.round(frames * (coveredWeight + frontend.weight(part)) / totalWeight));
                    int length = target - assigned;
                    if (length <= 0 || part.isBlank()) continue;
                    if (length > maxFrames) break;
                    int[] ids = frontend.ids(part, transcript, lang, instruction);
                    if (length > chosen.capacity(ids.length + refFrames, htp)) break;
                    best = new Part(ids, end, length);
                    if (boundary == lines && endsWithClausePunctuation(part)) pause = best;
                }
                if (pause != null) best = pause;
                if (best != null) break;
            }
            if (best == null) return null;
            parts.add(best);
            assigned += best.frames;
            coveredWeight += frontend.weight(text.substring(start, best.end));
            start = best.end;
        }
        return parts;
    }

    private static boolean endsWithClausePunctuation(String text) {
        int end = text.length();
        while (end > 0 && Character.isWhitespace(text.charAt(end - 1))) end--;
        return end > 0 && "，、；：,;:".indexOf(text.charAt(end - 1)) >= 0;
    }

    private void openBucket(Bucket chosen, OmniHtp htp) {
        if (handle != 0 && chosen.size == bucket && htpLoaded == (htp != null)) return;
        close();
        handle = open(root.getAbsolutePath(), chosen.size, htp == null ? 0 : chosen.split,
            htp == null ? 0 : chosen.gpuLayers, gpu.getAbsolutePath(),
            htp == null ? null : htp.getBackend().getAbsolutePath(),
            htp == null ? null : htp.getCache().getAbsolutePath());
        bucket = chosen.size;
        htpLoaded = htp != null;
    }

    private float[] generatePart(int[] ids, int frames, int seed, OmniSynthesisOptions options) {
        return generate(handle, ids, codes, frames, rms, seed,
            options.getSteps(), options.getGuidanceScale(), options.getPositionTemperature(), options.getPostprocessOutput());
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
