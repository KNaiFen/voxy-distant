package dev.voxydistant.smoke.mixin;
import com.mojang.blaze3d.platform.Window;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
@Mixin(Window.class)
public class HiddenWindowMixin {
    @Redirect(method="<init>",at=@At(value="INVOKE",target="Lorg/lwjgl/glfw/GLFW;glfwWindowHint(II)V",remap=false))
    private void hints(int hint,int value){
        org.lwjgl.glfw.GLFW.glfwWindowHint(hint,value);
        if(Boolean.getBoolean("voxyDistant.hiddenWindow")){org.lwjgl.glfw.GLFW.glfwWindowHint(org.lwjgl.glfw.GLFW.GLFW_VISIBLE,org.lwjgl.glfw.GLFW.GLFW_FALSE);org.lwjgl.glfw.GLFW.glfwWindowHint(org.lwjgl.glfw.GLFW.GLFW_FOCUSED,org.lwjgl.glfw.GLFW.GLFW_FALSE);}
    }
    @Redirect(method="<init>",at=@At(value="INVOKE",target="Lorg/lwjgl/glfw/GLFW;glfwShowWindow(J)V"),require=0)
    private void show(long window){if(!Boolean.getBoolean("voxyDistant.hiddenWindow"))org.lwjgl.glfw.GLFW.glfwShowWindow(window);}
}
