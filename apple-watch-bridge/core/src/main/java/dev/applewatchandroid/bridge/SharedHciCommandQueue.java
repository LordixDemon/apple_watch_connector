package dev.applewatchandroid.bridge;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.function.Predicate;
import static dev.applewatchandroid.bridge.SharedHciAclBudget.Client;

/** One physical command at a time; replies are returned only to its submitting stack. */
final class SharedHciCommandQueue {
    record Command(Client client,byte[] bytes) {
        int opcode() { return (bytes[0]&255)|((bytes[1]&255)<<8); }
        void destroy() { Arrays.fill(bytes,(byte)0); }
    }
    private final ArrayDeque<Command> android=new ArrayDeque<>(),watch=new ArrayDeque<>(),internal=new ArrayDeque<>();
    private Command pending;
    private Client previous=Client.WATCH;
    private int credits=1;

    Command offer(Client client,byte[] bytes) {
        if(client==null || bytes==null || bytes.length<3 || (bytes[2]&255)!=bytes.length-3)
            throw new IllegalArgumentException("Invalid shared HCI command");
        var queue=queue(client);
        if(queue.size()>=64)throw new IllegalStateException("Shared HCI command queue full");
        var command=new Command(client,bytes.clone());queue.add(command);return command;
    }
    Command offerInternal(byte[] bytes) {
        if(bytes==null || bytes.length<3 || (bytes[2]&255)!=bytes.length-3)
            throw new IllegalArgumentException("Invalid internal HCI command");
        if(internal.size()>=16)throw new IllegalStateException("Shared HCI control queue full");
        var command=new Command(null,bytes.clone());internal.add(command);return command;
    }
    Command pending() { return pending; }
    boolean hasQueued(Client client,int opcode) { return queue(client).stream().anyMatch(command->command.opcode()==opcode); }
    Command next() {
        return next(command->true);
    }
    Command peek(Predicate<Command> eligible) {
        if(pending!=null || credits==0)return null;
        if(!internal.isEmpty())return internal.peek();
        var selected=queue(previous==Client.ANDROID?Client.WATCH:Client.ANDROID);
        if(selected.isEmpty() || !eligible.test(selected.peek()))selected=queue(previous);
        return selected.isEmpty() || !eligible.test(selected.peek())?null:selected.peek();
    }
    Command next(Predicate<Command> eligible) {
        Command selected=peek(eligible);
        if(selected==null)return null;
        pending=selected;
        if(pending.client()==null)internal.remove();
        else { queue(pending.client()).remove();previous=pending.client(); }
        credits--;
        return pending;
    }
    /** Validates before consuming a pending command, including unsolicited opcode-zero credit events. */
    Client response(byte[] event) {
        if(event==null || event.length<5 || (event[0]==0x0f && event.length<6) || (event[1]&255)!=event.length-2 ||
                (event[0]!=0x0e && event[0]!=0x0f))throw new IllegalArgumentException("Invalid HCI command response");
        boolean complete=event[0]==0x0e;
        int opcode=complete?(event[3]&255)|((event[4]&255)<<8):(event[4]&255)|((event[5]&255)<<8);
        int available=event[complete?2:3]&255;
        if(opcode==0) { credits=available;return null; }
        if(pending==null || pending.opcode()!=opcode)throw new IllegalStateException("Unexpected shared HCI command response");
        Client client=pending.client();pending.destroy();pending=null;credits=available;
        return client;
    }
    void removeQueued(Client client) {
        var queue=queue(client);
        while(!queue.isEmpty())queue.remove().destroy();
    }
    void close() {
        removeQueued(Client.ANDROID);removeQueued(Client.WATCH);
        while(!internal.isEmpty())internal.remove().destroy();
        if(pending!=null)pending.destroy();pending=null;credits=0;
    }
    private ArrayDeque<Command> queue(Client client) { return client==Client.ANDROID?android:watch; }
}
