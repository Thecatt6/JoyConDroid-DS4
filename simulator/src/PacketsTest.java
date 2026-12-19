package dev.hidbridge.switchsim;
final class PacketsTest {
 public static void main(String[] args) {
  byte[] p=Packets.command(17,2);
  if(p.length!=49 || !Packets.hex(p).startsWith("0101000140400001404002"))throw new AssertionError();
  for(int i=0;i<Packets.COMMANDS.length;i++) {
   p=Packets.command(i,Packets.COMMANDS[i]);
   if(p.length!=49 || p[0]!=1 || p[1]!=i || (p[10]&255)!=Packets.COMMANDS[i][0])throw new AssertionError();
  }
  if(Packets.rumble(1,true)[0]!=0x10 || Packets.rumble(1,true)[5]!=0x60 || Packets.rumble(1,false)[9]!=0x40)throw new AssertionError();
  System.out.println("Android simulator packet fixtures PASS");
 }
}
