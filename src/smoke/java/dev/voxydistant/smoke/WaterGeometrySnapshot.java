package dev.voxydistant.smoke;

import com.google.gson.*;
import java.nio.*;
import java.util.*;
import me.cortex.voxy.client.core.rendering.section.backend.mdic.MDICViewport;
import me.cortex.voxy.client.core.IGetVoxyRenderSystem;
import static org.lwjgl.opengl.GL45C.*;

/** One bounded read-only inventory at the real transparent draw, plus a small observed ROI. */
public final class WaterGeometrySnapshot {
    private static JsonObject result;
    private static boolean armed;
    private static int x,y,width,height;
    private static boolean suppressSides;
    private static int suppressedGeometry;
    private static final java.util.List<Long> suppressedAddresses=new java.util.ArrayList<>(),suppressedWords=new java.util.ArrayList<>();
    public static JsonObject command(JsonObject request){
        if(request.get("action").getAsString().equals("arm")){
            if(armed)throw new IllegalStateException("Snapshot already armed");
            x=request.get("x").getAsInt();y=request.get("y").getAsInt();width=request.get("width").getAsInt();height=request.get("height").getAsInt();
            if(x<0||y<0||width<1||height<1||width*height>16384)throw new IllegalArgumentException("Invalid ROI");
            suppressSides=request.has("suppressSides")&&request.get("suppressSides").getAsBoolean();result=new JsonObject();armed=true;
        } else if(request.get("action").getAsString().equals("restore")){
            for(int i=0;i<suppressedAddresses.size();i++)glNamedBufferSubData(suppressedGeometry,suppressedAddresses.get(i),new long[]{suppressedWords.get(i)});
            suppressedAddresses.clear();suppressedWords.clear();suppressSides=false;var out=new JsonObject();out.addProperty("restored",true);return out;
        }
        var out=new JsonObject();out.addProperty("ready",result!=null&&result.has("complete"));if(result!=null)out.add("snapshot",result);return out;
    }
    private static int[] words(int buffer,long offset,int count){
        if(offset<0||offset+count*4L>glGetNamedBufferParameteri64(buffer,GL_BUFFER_SIZE))throw new IllegalStateException("Read outside GPU buffer");
        int[] values=new int[count];glGetNamedBufferSubData(buffer,offset,values);return values;
    }
    private static JsonElement json(Object value){return new Gson().toJsonTree(value);}
    public static void before(MDICViewport viewport){
        if(!armed)return;
        if(x+width>viewport.width||y+height>viewport.height)throw new IllegalArgumentException("ROI exceeds frame");
        result.add("camera",json(new double[]{viewport.cameraX,viewport.cameraY,viewport.cameraZ}));
        result.add("mvp",json(viewport.MVP.get(new float[16])));result.add("section",json(new int[]{viewport.section.x,viewport.section.y,viewport.section.z}));
        result.add("roi",json(new int[]{x,y,width,height}));result.addProperty("frame",viewport.frameId);
        int count=words(viewport.drawCountCallBuffer.id,16,1)[0];if(count<0||count>8192)throw new IllegalStateException("Draw count exceeds snapshot bound");
        int draw=glGetInteger(GL_DRAW_INDIRECT_BUFFER_BINDING),geometry=glGetIntegeri(GL_SHADER_STORAGE_BUFFER_BINDING,1),position=glGetIntegeri(GL_SHADER_STORAGE_BUFFER_BINDING,5),model=glGetIntegeri(GL_SHADER_STORAGE_BUFFER_BINDING,3);
        int[] commands=words(draw,400000L*20,count*5);var owners=new JsonArray();var models=new TreeSet<Integer>();long bytes=0;var suppressed=new JsonArray();
        for(int i=0;i<count;i++){
            int at=i*5,quads=commands[at]/6;if(commands[at]%6!=0||commands[at+1]!=1)throw new IllegalStateException("Unexpected draw layout");
            bytes+=quads*8L;if(bytes>32L*1024*1024)throw new IllegalStateException("Geometry read exceeds32MiB");
            int[] raw=words(geometry,Integer.toUnsignedLong(commands[at+3])*2,quads*2);
            if(suppressSides){
                int[] positionWords=words(position,Integer.toUnsignedLong(commands[at+4])*8,2);
                int lod=positionWords[0]>>>28,sx=(positionWords[1]<<4)>>8,sy=(positionWords[0]<<4)>>24,sz=(((positionWords[0]&0xfffff)<<4)|(positionWords[1]>>>28));sz=(sz<<8)>>8;
                for(int q=0;q<quads;q++){
                    long bits=Integer.toUnsignedLong(raw[q*2])|((long)raw[q*2+1]<<32);int face=(int)bits&7;
                    if(face<2)continue;
                    int qmodel=(int)(bits>>>26)&65535;int[] modelWords=words(model,qmodel*64L,16);
                    if((modelWords[6]&4)==0)continue;
                    // Exact previously observed residual plane: x704, y14..16, z1680..1686.
                    int wx=(sx*32+(int)((bits>>>21)&31))<<lod,wy=(sy*32+(int)((bits>>>16)&31))<<lod,wz=(sz*32+(int)((bits>>>11)&31))<<lod;
                    int plane=wx+((face==5?1:0)<<lod);
                    if((face==4||face==5)&&plane==704&&wy<=16&&wy+((((int)(bits>>>3)&15)+1)<<lod)>=14&&wz<=1686&&wz+((((int)(bits>>>7)&15)+1)<<lod)>=1680){
                        long address=Integer.toUnsignedLong(commands[at+3])*2+q*8L;suppressedGeometry=geometry;suppressedAddresses.add(address);suppressedWords.add(bits);glNamedBufferSubData(geometry,address,new long[]{0});
                        var item=new JsonObject();item.add("position",json(positionWords));item.addProperty("quad",q);item.addProperty("word",Long.toUnsignedString(bits));suppressed.add(item);
                    }
                }
            }
            for(int q=0;q<quads;q++){long bits=Integer.toUnsignedLong(raw[q*2])|((long)raw[q*2+1]<<32);models.add((int)(bits>>>26)&65535);}
            var owner=new JsonObject();owner.add("position",json(words(position,Integer.toUnsignedLong(commands[at+4])*8,2)));
            int[] packedPosition=words(position,Integer.toUnsignedLong(commands[at+4])*8,2);
            int level=packedPosition[0]>>>28,sx=(packedPosition[1]<<4)>>8,sy=(packedPosition[0]<<4)>>24,sz=(((packedPosition[0]&0xfffff)<<4)|(packedPosition[1]>>>28));sz=(sz<<8)>>8;
            var section=IGetVoxyRenderSystem.getNullable().getEngine().acquireIfExists(level,sx,sy,sz);
            if(section!=null){try{
                int[] codes=new int[18];long[] sectionRaw=section._unsafeGetRawDataArray();for(long voxel:sectionRaw){int code=(int)(voxel>>>7)&31;if(code<codes.length)codes[code]++;}owner.add("summaryCodes",json(codes));
                var coverage=section.getWorldEngine().getCoverage();owner.addProperty("generation",coverage==null?0:coverage.meshGeneration(section.key));
                var samples=new JsonArray();for(int q=0;q<quads&&samples.size()<8;q++){long bits=Integer.toUnsignedLong(raw[q*2])|((long)raw[q*2+1]<<32);if((bits&7)!=1||bits<0)continue;
                    int index=(int)((bits>>>16)&31)*1024+(int)((bits>>>11)&31)*32+(int)((bits>>>21)&31);var sample=new JsonObject();sample.addProperty("quad",q);sample.addProperty("word",Long.toUnsignedString(sectionRaw[index]));sample.addProperty("code",(sectionRaw[index]>>>7)&31);sample.addProperty("aboveCode",index<31*1024?(sectionRaw[index+1024]>>>7)&31:-1);samples.add(sample);}
                owner.add("unmarkedTopVoxels",samples);
            }finally{section.release();}}
            var packed=ByteBuffer.allocate(raw.length*4).order(ByteOrder.LITTLE_ENDIAN);for(int word:raw)packed.putInt(word);
            owner.addProperty("quadsLE",Base64.getEncoder().encodeToString(packed.array()));owners.add(owner);
        }
        result.add("owners",owners);result.addProperty("geometryBytes",bytes);
        result.add("suppressed",suppressed);
        var material=new JsonArray();for(int id:models){var value=new JsonObject();value.addProperty("id",id);value.add("words",json(words(model,id*64L,16)));material.add(value);}result.add("models",material);
        var system=IGetVoxyRenderSystem.getNullable();
        var modelService=(me.cortex.voxy.client.core.model.ModelBakerySubsystem)LodMetrics.field(system,"modelService");
        var factory=modelService.factory;var cpu=new JsonObject();cpu.add("mappings",json(factory._unsafeRawAccess()));cpu.add("metadata",json(LodMetrics.field(factory,"metadataCache")));cpu.add("fluidLUT",json(LodMetrics.field(factory,"fluidStateLUT")));result.add("cpuModelData",cpu);
        result.add("before",pixels(viewport.height));
    }
    public static void after(MDICViewport viewport){if(!armed)return;result.add("after",pixels(viewport.height));result.addProperty("complete",true);armed=false;}
    private static JsonObject pixels(int frameHeight){
        int pbo=glGetInteger(GL_PIXEL_PACK_BUFFER_BINDING),read=glGetInteger(GL_READ_FRAMEBUFFER_BINDING),draw=glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING),readBuffer=glGetInteger(GL_READ_BUFFER);
        int[] names={GL_PACK_ALIGNMENT,GL_PACK_ROW_LENGTH,GL_PACK_SKIP_PIXELS,GL_PACK_SKIP_ROWS,GL_PACK_IMAGE_HEIGHT,GL_PACK_SKIP_IMAGES,GL_PACK_SWAP_BYTES,GL_PACK_LSB_FIRST},saved=new int[names.length];for(int i=0;i<names.length;i++)saved[i]=glGetInteger(names[i]);
        glBindFramebuffer(GL_READ_FRAMEBUFFER,draw);int targetRead=glGetInteger(GL_READ_BUFFER);var out=new JsonObject();
        try{
            glBindBuffer(GL_PIXEL_PACK_BUFFER,0);for(int i=0;i<names.length;i++)glPixelStorei(names[i],i==0?1:0);glReadBuffer(draw==0?GL_BACK:GL_COLOR_ATTACHMENT0);
            var colour=org.lwjgl.BufferUtils.createByteBuffer(width*height*4);var depth=org.lwjgl.BufferUtils.createByteBuffer(width*height*4);
            glReadPixels(x,frameHeight-y-height,width,height,GL_RGBA,GL_UNSIGNED_BYTE,colour);glReadPixels(x,frameHeight-y-height,width,height,GL_DEPTH_COMPONENT,GL_FLOAT,depth);
            byte[] rgba=new byte[colour.remaining()],z=new byte[depth.remaining()];colour.get(rgba);depth.get(z);out.addProperty("rgba",Base64.getEncoder().encodeToString(rgba));out.addProperty("depth",Base64.getEncoder().encodeToString(z));
        }finally{glReadBuffer(targetRead);glBindFramebuffer(GL_READ_FRAMEBUFFER,read);glReadBuffer(readBuffer);for(int i=0;i<names.length;i++)glPixelStorei(names[i],saved[i]);glBindBuffer(GL_PIXEL_PACK_BUFFER,pbo);}
        return out;
    }
}
