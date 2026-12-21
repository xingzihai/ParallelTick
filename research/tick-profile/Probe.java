package profile;

import java.lang.instrument.*;
import java.security.ProtectionDomain;
import java.util.*;
import org.objectweb.asm.*;
import static org.objectweb.asm.Opcodes.*;

// Only the pinned official 1.20.1 bundle. No changes to installed game files.
public final class Probe implements ClassFileTransformer {
    static final String SERVER="net/minecraft/server/MinecraftServer", M="profile/Meter";
    static final List<String> METHODS=List.of(
        SERVER+".b(Ljava/util/function/BooleanSupplier;)V", // tickChildren
        "aif.a(Lbfj;)V",                                  // tickNonPassenger
        "bfz.fd()V",                                      // pushEntities
        "cmm.a(Lbfj;Leed;Ljava/util/function/Predicate;)Ljava/util/List;",
        "cmm.a(Ldfz;Leed;Ljava/util/function/Predicate;)Ljava/util/List;",
        "bfj.a(Lbgf;Leei;)V",                             // move
        "bgb.fc()V",                                      // serverAiStep
        "bha.a(Laif;Lbfz;)V",                             // Brain.tick
        "bqf.b(Laif;Lbfz;)V",                             // Sensor.tick
        "bpy.a(Laif;Lbfz;)V",                             // nearest living sensor
        "dxv.a(Lcmz;Lbgb;Ljava/util/Set;FIF)Ldxt;",        // path finder
        "aid.t()V",                                       // tickChunks
        "cmm.P()V");                                      // tickBlockEntities
    static boolean audit, sample;
    public static void premain(String args,Instrumentation inst) throws Exception {
        audit="audit".equals(args);
        sample="sample".equals(args);
        if(!audit&&!sample&&!"timing".equals(args))throw new IllegalArgumentException(args);
        Meter.open(audit,sample);
        inst.addTransformer(new Probe());
    }
    @Override public byte[] transform(ClassLoader loader,String owner,Class<?> c,
                                     ProtectionDomain d,byte[] bytes){
        if(owner==null || !(owner.equals(SERVER) || (!sample &&
              ((audit && owner.equals("dfw")) || METHODS.stream().anyMatch(m->m.startsWith(owner+"."))))))
            return null;
        try {
            ClassReader r=new ClassReader(bytes);
            ClassWriter w=new ClassWriter(r,ClassWriter.COMPUTE_MAXS);
            r.accept(new ClassVisitor(ASM9,w){
                @Override public MethodVisitor visitMethod(int flags,String name,String desc,
                                                           String sig,String[] ex){
                    var mv=super.visitMethod(flags,name,desc,sig,ex);
                    int id=METHODS.indexOf(owner+"."+name+desc);
                    if(audit&&owner.equals("dfw"))return auditBoxes(mv);
                    if(id<0 || (sample&&id!=0))return mv;
                    System.out.println("R1_HOOK "+id);
                    return new MethodVisitor(ASM9,mv){
                        public void visitCode(){
                            super.visitCode();
                            if(id==0){
                                mv.visitVarInsn(ALOAD,0);
                                mv.visitMethodInsn(INVOKEVIRTUAL,SERVER,"ag","()I",false);
                                call("begin","(I)V");
                            }else{
                                mv.visitLdcInsn(id);
                                call("enter","(I)V");
                            }
                        }
                        void call(String n,String s){mv.visitMethodInsn(INVOKESTATIC,M,n,s,false);}
                        public void visitInsn(int opcode){
                            if(opcode>=IRETURN && opcode<=RETURN){
                                if(audit&&(id==3||id==4)){
                                    mv.visitInsn(DUP);
                                    call("result","(Ljava/util/List;)V");
                                }
                                mv.visitLdcInsn(id);
                                call("exit","(I)V");
                            }
                            super.visitInsn(opcode);
                        }
                    };
                }
            },0);
            return w.toByteArray();
        }catch(Throwable e){
            e.printStackTrace();
            Runtime.getRuntime().halt(71);
            return null;
        }
    }
    // Track the entity and the exact box already loaded by EntitySection.
    static MethodVisitor auditBoxes(MethodVisitor mv){
        return new MethodVisitor(ASM9,mv){
            public void visitMethodInsn(int op,String o,String n,String d,boolean itf){
                if(o.equals("dfs")&&n.equals("cE")&&d.equals("()Leed;")){
                    System.out.println("R1_BOX");
                    mv.visitInsn(DUP);
                    super.visitMethodInsn(op,o,n,d,itf);
                    mv.visitInsn(DUP_X1);
                    mv.visitMethodInsn(INVOKESTATIC,M,"box","(Ljava/lang/Object;Ljava/lang/Object;)V",false);
                }else{
                    super.visitMethodInsn(op,o,n,d,itf);
                    if(o.equals("eed")&&n.equals("c")&&d.equals("(Leed;)Z")){
                        mv.visitInsn(DUP);
                        mv.visitMethodInsn(INVOKESTATIC,M,"hit","(Z)V",false);
                    }
                }
            }
        };
    }
}
