package dev.renakoni.voicebox.model.omnivoice;

import org.json.JSONArray;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.text.Normalizer;
import java.util.*;
import java.util.regex.*;

final class Frontend {
    private final int[] bytes = new int[256];
    private final Map<Long,Long> merges = new HashMap<>();
    private final Map<String,Integer> special = new HashMap<>();
    private final Pattern boundaries;
    private final int[] starts;
    private final double[] weights;
    private static final Pattern PIECE = Pattern.compile("(?i:'s|'t|'re|'ve|'m|'ll|'d)|[^\\r\\n\\p{L}\\p{N}]?\\p{L}+|\\p{N}| ?[^\\s\\p{L}\\p{N}]+[\\r\\n]*|\\s*[\\r\\n]+|\\s+(?!\\S)|\\s+");
    private static long pair(int a,int b) { return ((long)a<<32) | (b&0xffffffffL); }

    Frontend(File root) throws Exception {
        try(DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(new File(root,"bpe.bin"))))) {
            for(int i=0;i<256;i++) bytes[i]=in.readInt();
            int count=in.readInt();
            for(int rank=0;rank<count;rank++) {
                int left=in.readInt(),right=in.readInt(),id=in.readInt();
                merges.put(pair(left,right),pair(rank,id));
            }
            int added=in.readInt();
            for(int i=0;i<added;i++) { int id=in.readInt(); special.put(in.readUTF(),id); }
        }
        ArrayList<String> patterns=new ArrayList<>();
        for(String s:special.keySet()) patterns.add(Pattern.quote(s));
        patterns.add("\\[(?:laughter|sigh|confirmation-en|question-en|question-ah|question-oh|question-ei|question-yi|surprise-ah|surprise-oh|surprise-wa|surprise-yo|dissatisfaction-hnn)\\]");
        boundaries=Pattern.compile(String.join("|",patterns));
        String ranges=new String(Files.readAllBytes(new File(root,"duration.json").toPath()),StandardCharsets.UTF_8);
        JSONArray data=new JSONArray(ranges);
        starts=new int[data.length()]; weights=new double[starts.length];
        for(int i=0;i<starts.length;i++) {starts[i]=data.getJSONArray(i).getInt(0);weights[i]=data.getJSONArray(i).getDouble(1);}
    }

    private void ordinary(String src,List<Integer> out) {
        Matcher matcher=PIECE.matcher(src);
        while(matcher.find()) {
            byte[] utf=matcher.group().getBytes(StandardCharsets.UTF_8);
            int[] ids=new int[utf.length];
            int length=ids.length;
            for(int i=0;i<length;i++) ids[i]=bytes[utf[i]&255];
            while(length>1) {
                long best=Long.MAX_VALUE;
                int pos=-1;
                for(int i=0;i<length-1;i++){
                    Long merge=merges.get(pair(ids[i],ids[i+1]));
                    if(merge!=null && merge<best){best=merge; pos=i;}
                }
                if(pos<0) break;
                ids[pos]=(int)best;
                System.arraycopy(ids,pos+2,ids,pos+1,length-pos-2);
                length--;
            }
            for(int i=0;i<length;i++) out.add(ids[i]);
        }
    }
    int[] ids(String text,String ref,String lang,String instruct) {
        String full=((ref.isEmpty()?"":ref.trim()+" ")+text.trim()).replaceAll("[\\r\\n]+","")
                .replace('（','(').replace('）',')').replaceAll("[ \\t]+"," ")
                .replaceAll("(?<=[一-鿿])\\s+|\\s+(?=[一-鿿])","");
        String src=Normalizer.normalize((ref.isEmpty()?"":"<|denoise|>")+"<|lang_start|>"+lang+"<|lang_end|><|instruct_start|>"
                +instruct+"<|instruct_end|><|text_start|>"+full+"<|text_end|>",Normalizer.Form.NFC);
        List<Integer> tokens=new ArrayList<>();
        Matcher matcher=boundaries.matcher(src);
        int last=0;
        while(matcher.find()) {
            ordinary(src.substring(last,matcher.start()),tokens);
            Integer id=special.get(matcher.group());
            if(id!=null) tokens.add(id); else ordinary(matcher.group(),tokens);
            last=matcher.end();
        }
        ordinary(src.substring(last),tokens);
        return tokens.stream().mapToInt(Integer::intValue).toArray();
    }
    private double weight(String text) {
        return text.codePoints().mapToDouble(cp -> {
            int i=Arrays.binarySearch(starts,cp);
            return weights[i>=0?i:-i-2];
        }).sum();
    }
    int duration(String text,String ref,int refFrames,double speed) {
        double frames=refFrames>0 ? weight(text)*refFrames/weight(ref) : weight(text)*25/weight("Nice to meet you.");
        double estimated=frames<50 ? 50*Math.cbrt(frames/50) : frames;
        return Math.max(1,(int)(estimated/speed));
    }
}
