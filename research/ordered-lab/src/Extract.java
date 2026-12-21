package lab;

import java.util.*;
import java.util.concurrent.*;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;

/** Demonstrate extraction of an entire fixed call sequence with no task metadata.
 * Only these compiled fixture methods and these exact private objects can run.
 */
final class Extract {
    private static final String TYPE=Type.getInternalName(TraceTest.Actor.class);
    private static final String SIG="(L"+TYPE+";L"+TYPE+";)V";
    private static final String OWNER=Type.getInternalName(Extract.class);
    record Call(int receiver,String name,int immediate) {}

    static void program(TraceTest.Actor left,TraceTest.Actor right) {
        left.set(1);
        right.set(2);
        left.shift(3);
        right.shift(4);
        left.move(5);
        right.move(-2);
        right.callback(2);
        left.move(7);
        right.move(8);
    }

    static void branch(TraceTest.Actor a,TraceTest.Actor b) {
        if (a.x<5) b.move(2);
    }
    static void dynamic(TraceTest.Actor a,TraceTest.Actor b) {
        a.set(b.x);
    }

    // Fail the whole plan before executing any prefix. Never infer a call from
    // a method name alone or drop unsupported JVM instructions.
    static List<Call> extract(ClassNode cls,String name) {
        if (!cls.name.equals(OWNER)) throw new IllegalArgumentException();
        MethodNode m=cls.methods.stream().filter(x->x.name.equals(name) && x.desc.equals(SIG))
                .findFirst().orElseThrow();
        if ((m.access & (ACC_STATIC|ACC_SYNCHRONIZED))!=ACC_STATIC || !m.tryCatchBlocks.isEmpty())
            return List.of();
        var code=new ArrayList<AbstractInsnNode>();
        for(var op:m.instructions) if(op.getOpcode()>=0) code.add(op);
        if(code.size()%4!=1 || code.get(code.size()-1).getOpcode()!=RETURN) return List.of();
        var plan=new ArrayList<Call>();
        for(int i=0;i<code.size()-1;i+=4) {
            if(!(code.get(i) instanceof VarInsnNode load) || load.getOpcode()!=ALOAD
                    || load.var<0 || load.var>1) return List.of();
            var arg=code.get(i+1);
            int value, opcode=arg.getOpcode();
            if(opcode>=ICONST_M1 && opcode<=ICONST_5) value=opcode-ICONST_0;
            else if(opcode==BIPUSH || opcode==SIPUSH) value=((IntInsnNode)arg).operand;
            else return List.of();
            if(!(code.get(i+2) instanceof MethodInsnNode invoke) || invoke.getOpcode()!=INVOKEVIRTUAL
                    || !invoke.owner.equals(TYPE) || !invoke.desc.equals("(I)J")
                    || code.get(i+3).getOpcode()!=POP2) return List.of();
            plan.add(new Call(load.var,invoke.name,value));
        }
        return List.copyOf(plan);
    }
    static void check() throws Exception {
        var cls=Effects.of(Extract.class);
        var plan=extract(cls,"program");
        TraceTest.require(plan.size()==9 && extract(cls,"dynamic").isEmpty()
                && extract(cls,"branch").isEmpty(),"partial translation");
        var pool=Executors.newFixedThreadPool(4);
        try {
            for(boolean alias:new boolean[]{false,true}) {
                var a=new TraceTest.Actor();var b=alias?a:new TraceTest.Actor();
                var c=new TraceTest.Actor();var d=alias?c:new TraceTest.Actor();
                TraceTest.events.clear();
                program(a,b);
                var oracle=List.copyOf(TraceTest.events);
                TraceTest.events.clear();
                var graph=new Waves();
                for(Call call:plan) {
                    var owner=call.receiver()==0?c:d;
                    var op=Objects.requireNonNull(TraceTest.ops.get(call.name()));
                    graph.add(new Waves.Task(owner,op.effect(),()->op.apply(owner,call.immediate())));
                }
                graph.execute(pool,4);
                TraceTest.require(TraceTest.events.equals(oracle) && a.x==c.x && a.y==c.y &&
                        b.x==d.x && b.y==d.y,"compiled trace mismatch");
                TraceTest.require(graph.width()==(alias?2:4) && graph.depth()==(alias?7:4),"wrong graph");
                System.out.println("EXTRACT calls="+plan.size()+" alias="+alias+" levels="+graph.depth()
                        +" maxWidth="+graph.width()+" mismatches=0");
            }
        } finally {pool.shutdownNow();}
    }
}
