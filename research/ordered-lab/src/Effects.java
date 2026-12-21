package lab;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.jar.*;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;

/** Conservative, intraprocedural footprint for a deliberately small JVM subset.
 * Class files are read as data. A report never authorizes execution of a mod.
 */
final class Effects {
    record Footprint(Set<String> reads, Set<String> writes, String reason) {
        boolean known() { return reason.equals("known"); }
        String category() {
            if (!known()) return reason;
            return !writes.isEmpty() ? "localWrite" : reads.isEmpty() ? "scalar" : "localRead";
        }
    }
    static Footprint reject(String why) { return new Footprint(Set.of(),Set.of(),why); }
    static boolean primitive(Type t) { return t.getSort() >= Type.BOOLEAN && t.getSort() <= Type.DOUBLE; }

    static ClassNode read(InputStream in) throws IOException {
        ClassNode cls = new ClassNode();
        new ClassReader(in).accept(cls, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return cls;
    }
    static ClassNode of(Class<?> type) throws IOException {
        try (var in = type.getResourceAsStream("/"+Type.getInternalName(type)+".class")) {
            if (in == null) throw new IOException(type.getName());
            return read(in);
        }
    }
    static Footprint find(ClassNode cls, String name, String desc) {
        for (MethodNode m: cls.methods)
            if (m.name.equals(name) && m.desc.equals(desc)) return inspect(cls,m);
        throw new IllegalArgumentException(name+desc);
    }

    static Footprint inspect(ClassNode cls, MethodNode m) {
        if (m.name.startsWith("<") || (m.access & (ACC_ABSTRACT|ACC_NATIVE|ACC_SYNCHRONIZED)) != 0
                || !m.tryCatchBlocks.isEmpty() || m.instructions.size()==0) return reject("boundary");
        for (Type arg: Type.getArgumentTypes(m.desc)) if (!primitive(arg)) return reject("reference");
        if (!primitive(Type.getReturnType(m.desc)) && Type.getReturnType(m.desc) != Type.VOID_TYPE)
            return reject("reference");
        Set<String> r=new TreeSet<>(), w=new TreeSet<>();
        boolean instance=(m.access & ACC_STATIC)==0;
        // No reference-producing opcodes except ALOAD 0, no reference parameters
        // or ASTORE. For verified bytecode the only possible receiver is this.
        for (var ins: m.instructions) {
            int op=ins.getOpcode();
            if (op<0) continue;
            if (op==GETFIELD || op==PUTFIELD) {
                var f=(FieldInsnNode)ins;
                if (!instance || !cls.name.equals(f.owner) || !primitive(Type.getType(f.desc)))
                    return reject("otherField");
                FieldNode field=null;
                for (var item: cls.fields)
                    if (item.name.equals(f.name) && item.desc.equals(f.desc)) { field=item; break; }
                if (field==null || (field.access & (ACC_VOLATILE|ACC_STATIC))!=0 ||
                        (op==PUTFIELD && (field.access & ACC_FINAL)!=0)) return reject("otherField");
                (op==GETFIELD?r:w).add(f.name+":"+f.desc);
                continue;
            }
            if (op==ALOAD && instance && ((VarInsnNode)ins).var==0) continue;
            if (op==LDC && ((LdcInsnNode)ins).cst instanceof Number) continue;
            if (ins instanceof JumpInsnNode j && op>=IFEQ && op<=GOTO &&
                    m.instructions.indexOf(j.label)>m.instructions.indexOf(ins)) continue;
            if (op==IDIV || op==IREM || op==LDIV || op==LREM) return reject("mayThrow");
            if (op==NOP || (op>=ICONST_M1 && op<=SIPUSH) || (op>=ILOAD && op<=DLOAD) ||
                (op>=ISTORE && op<=DSTORE) || (op>=POP && op<=DCMPG) ||
                (op>=IRETURN && op<=DRETURN) || op==RETURN) continue;
            if (op>=INVOKEVIRTUAL && op<=INVOKEDYNAMIC) return reject("call");
            return reject("other");
        }
        return new Footprint(Set.copyOf(r),Set.copyOf(w),"known");
    }

    static final List<String> GROUPS=List.of("scalar","localRead","localWrite","boundary",
            "reference","call","otherField","mayThrow","other");
    public static void main(String[] args) throws IOException {
        System.out.println("input,classes,methods,"+String.join(",",GROUPS));
        for (String arg: args) {
            String[] kv=arg.split("=",2);
            if (kv.length!=2 || !kv[0].matches("[A-Za-z0-9_.-]+")) throw new IllegalArgumentException(arg);
            Map<String,Integer> counts=new HashMap<>();
            int classes=0, methods=0;
            try (JarFile jar=new JarFile(Path.of(kv[1]).toFile(),false)) {
                for (var file: Collections.list(jar.entries())) {
                    if (!file.getName().endsWith(".class") || file.getName().startsWith("META-INF/")) continue;
                    try (var stream=jar.getInputStream(file)) {
                        ClassNode cls=read(stream);
                        classes++;
                        for (MethodNode method: cls.methods) {
                            counts.merge(inspect(cls,method).category(),1,Integer::sum);
                            methods++;
                        }
                    }
                }
            }
            int total=0;
            StringBuilder line=new StringBuilder(kv[0]+","+classes+","+methods);
            for (String k: GROUPS) {
                int n=counts.getOrDefault(k,0);
                line.append(',').append(n);
                total+=n;
            }
            if (total!=methods || classes==0) throw new AssertionError(kv[0]);
            System.out.println(line);
        }
    }
}
