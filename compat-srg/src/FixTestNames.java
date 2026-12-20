import java.nio.file.*;
import org.objectweb.asm.*;
public class FixTestNames {
  public static void main(String[] args)throws Exception{
    try(var paths = Files.walk(Path.of("assay/classes"))){
      for (var p : paths.filter(f -> f.toString().endsWith(".class")).toList()){
        ClassReader cr = new ClassReader(Files.readAllBytes(p));
        ClassWriter cw = new ClassWriter(cr,0);
        cr.accept(new ClassVisitor(Opcodes.ASM9,cw){
          public MethodVisitor visitMethod(int a,String n,String d,String s,String[] x){
            return new MethodVisitor(Opcodes.ASM9,super.visitMethod(a,n,d,s,x)){
              public AnnotationVisitor visitAnnotation(String desc,boolean visible){
                AnnotationVisitor av = super.visitAnnotation(desc,visible);
                if(!desc.equals("Lnet/minecraft/gametest/framework/GameTest;")) return av;
                return new AnnotationVisitor(Opcodes.ASM9,av){
                  public void visit(String key,Object value){
                    super.visit(switch(key){
                      case "batch" -> "m_177043_";
                      case "template" -> "m_177046_";
                      case "timeoutTicks" -> "m_177042_";
                      default -> throw new IllegalArgumentException(key);
                    }, value);
                  }
                };
              }
            };
          }
        },0);
        Files.write(p,cw.toByteArray());
      }
    }
  }
}
