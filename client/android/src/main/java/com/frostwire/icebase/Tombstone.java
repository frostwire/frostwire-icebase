package com.frostwire.icebase;

import java.io.*;
import java.util.*;
import static java.nio.charset.StandardCharsets.US_ASCII;

// AOSP debuggerd/proto/tombstone.proto. Only follow Tombstone -> threads -> current_backtrace.
final class Tombstone {
    static final class Frame {
        String library="", function="", build="";
        long pc;
    }

    static StringBuilder json(InputStream input) {
        StringBuilder out=new StringBuilder("[");
        for (Frame f : read(input)) {
            if (out.length()>1) out.append(',');
            out.append(new Json().put("library",f.library).put("function",f.function)
                .put("build_id",f.build.toLowerCase(Locale.ROOT)).put("rel_pc",Long.toHexString(f.pc)));
        }
        return out.append(']');
    }

    static List<Frame> read(InputStream input) {
        if (input==null) return Collections.emptyList();
        try (InputStream stream=input) {
            byte[] bytes = new byte[1024*1024];
            int n=0;
            while (n<bytes.length) {
                int count=stream.read(bytes,n,bytes.length-n);
                if (count<0) break;
                if (count==0) throw new IOException();
                n+=count;
            }
            // Resolve the tid before decoding any thread. Map entries can come first.
            Proto root = new Proto(bytes,0,n);
            long tid=0;
            try {
                while (root.more()) {
                    int tag=root.tag();
                    if (tag==48) tid=root.integer();
                    else root.skip(tag);
                }
            } catch (EOFException truncated) {
                // At the read limit, retry only complete entries before the cut.
                if (n<bytes.length) throw truncated;
            }
            if (tid<=0 || tid>Integer.MAX_VALUE) return Collections.emptyList();
            root.pos=0;
            while (root.more()) {
                int tag=root.tag();
                if (tag!=130) { root.skip(tag); continue; }
                Proto entry=root.slice(), thread=null;
                long key=0;
                while (entry.more()) {
                    int k=entry.tag();
                    if (k==8) key=entry.integer();
                    else if (k==18) thread=entry.slice();
                    else entry.skip(k);
                }
                if (key==tid && thread!=null) return frames(thread,tid);
            }
        } catch (IOException | RuntimeException ignored) {}
        return Collections.emptyList();
    }

    private static List<Frame> frames(Proto thread,long tid) throws IOException {
        List<Frame> frames = new ArrayList<>();
        while (thread.more()) {
            int tag=thread.tag();
            if (tag==8) {
                if (thread.integer()!=tid) throw new IOException();
            } else if (tag==34 && frames.size()<64) {
                Proto frame=thread.slice();
                Frame f=new Frame();
                while (frame.more()) {
                    int k=frame.tag();
                    if (k==8) f.pc=frame.integer();
                    else if (k==34) f.function=frame.string(200);
                    else if (k==50) {
                        String file=frame.string(1024);
                        f.library=file.substring(Math.max(file.lastIndexOf('/'),file.lastIndexOf('!'))+1);
                    } else if (k==66) f.build=frame.string(128);
                    else frame.skip(k);
                }
                if (!f.function.matches("[A-Za-z0-9_$.:<>,~ *()&+\\[\\]-]{1,200}")) f.function="";
                if (!f.build.matches("[0-9a-fA-F]{1,128}")) f.build="";
                if (!f.library.matches("[A-Za-z0-9_+.-]{1,128}")) f.library="unknown";
                frames.add(f);
            } else thread.skip(tag);
        }
        return frames;
    }

    private static final class Proto {
        final byte[] bytes;
        final int end;
        int pos, fields;
        Proto(byte[] bytes,int start,int end) { this.bytes=bytes; pos=start; this.end=end; }
        boolean more() { return pos<end; }

        long integer() throws IOException {
            long n=0;
            for (int shift=0;shift<=63;shift+=7) {
                if (!more()) throw new EOFException();
                int b=bytes[pos++]&255;
                if (shift==63 && b>1) throw new IOException();
                n|=(long)(b&127)<<shift;
                if (b<128) return n;
            }
            throw new IOException();
        }

        int tag() throws IOException {
            long n=integer();
            if (++fields>32768 || n<8 || n>0xffffffffL) throw new IOException();
            return (int)n;
        }

        void advance(long size) throws IOException {
            if (size<0) throw new IOException();
            if (size>end-pos) throw new EOFException();
            pos+=(int)size;
        }

        Proto slice() throws IOException {
            long size=integer();
            int start=pos;
            advance(size);
            return new Proto(bytes,start,pos);
        }

        String string(int max) throws IOException {
            Proto s=slice();
            int n=s.end-s.pos;
            return n>max ? "" : new String(bytes,s.pos,n,US_ASCII);
        }

        void skip(int tag) throws IOException {
            switch (tag&7) {
                case 0: integer(); break;
                case 1: advance(8); break;
                case 2: advance(integer()); break;
                case 5: advance(4); break;
                default: throw new IOException();
            }
        }
    }
}
