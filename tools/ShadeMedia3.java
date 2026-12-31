import java.io.*;
import java.util.*;
import java.util.jar.*;
import org.objectweb.asm.*;
import org.objectweb.asm.commons.*;

/** Build-time shading: androidx.media3.* ->
 *  com.egymayor.muse.media3v181.* so Media3 1.8.1
 *  coexists with current 1.11.2 in one APK.
 *  Zero runtime overhead: direct calls, same process.
 *  Usage: ShadeMedia3 out.jar in1.jar [in2.jar...] */
public class ShadeMedia3 {
    static final String FROM = "androidx/media3/";
    static final String TO = "com/egymayor/muse/media3v181/";

    static String mapName(String n) {
        return n != null && n.startsWith(FROM)
                ? TO + n.substring(FROM.length()) : n;
    }
    static Object mapValue(Object v) {
        if (v instanceof String) {
            String s = (String) v;
            return s.replace("androidx.media3.",
                    "com.egymayor.muse.media3v181.")
                    .replace(FROM, TO);
        }
        if (v instanceof Handle) {
            // Lambda/method-ref bootstrap handles: without
            // remapping they point at current Media3
            // 1.11.2 classes (R8 crash, wrong runtime).
            Handle h = (Handle) v;
            return new Handle(h.getTag(),
                    mapName(h.getOwner()), h.getName(),
                    h.getDesc().replace(FROM, TO),
                    h.isInterface());
        }
        if (v instanceof Type) {
            Type t = (Type) v;
            if (t.getSort() == Type.METHOD)
                return Type.getMethodType(
                        t.getDescriptor().replace(FROM, TO));
            if (t.getSort() == Type.OBJECT)
                return Type.getObjectType(
                        mapName(t.getInternalName()));
            if (t.getSort() == Type.ARRAY)
                return Type.getType("[".repeat(
                        t.getDimensions())
                        + mapValue(t.getElementType()));
        }
        return v;
    }

    public static void main(String[] args) throws Exception {
        Remapper remapper = new Remapper() {
            @Override public String map(String internalName) {
                return mapName(internalName);
            }
            @Override public Object mapValue(Object value) {
                return ShadeMedia3.mapValue(value);
            }
        };
        Set<String> seen = new HashSet<>();
        try (JarOutputStream out = new JarOutputStream(
                new BufferedOutputStream(
                        new FileOutputStream(args[0])))) {
            for (int i = 1; i < args.length; i++) {
                try (JarFile jar = new JarFile(args[i])) {
                    Enumeration<JarEntry> e = jar.entries();
                    while (e.hasMoreElements()) {
                        JarEntry en = e.nextElement();
                        String name = en.getName();
                        if (en.isDirectory()
                                || name.startsWith("META-INF/")
                                && (name.endsWith(".SF")
                                    || name.endsWith(".RSA")
                                    || name.endsWith(".DSA"))
                                || name.equals("module-info.class"))
                            continue;
                        byte[] data;
                        try (InputStream in =
                                jar.getInputStream(en)) {
                            data = in.readAllBytes();
                        }
                        String outName = name;
                        if (name.endsWith(".class")) {
                            ClassReader cr = new ClassReader(data);
                            ClassWriter cw = new ClassWriter(0);
                            cr.accept(new ClassRemapper(cw,
                                    remapper), 0);
                            data = cw.toByteArray();
                            outName = mapName(name.substring(
                                    0, name.length() - 6))
                                    + ".class";
                        } else if (name.startsWith(
                                "META-INF/services/")) {
                            outName = "META-INF/services/"
                                    + name.substring(18)
                                    .replace("androidx.media3.",
                                    "com.egymayor.muse.media3v181.");
                            data = new String(data, "UTF-8")
                                    .replace("androidx.media3.",
                                    "com.egymayor.muse.media3v181.")
                                    .getBytes("UTF-8");
                        }
                        if (!seen.add(outName)) continue;
                        JarEntry oe = new JarEntry(outName);
                        oe.setTime(0);
                        out.putNextEntry(oe);
                        out.write(data);
                        out.closeEntry();
                    }
                }
            }
        }
        System.out.println("shaded " + seen.size()
                + " entries -> " + args[0]);
    }
}
