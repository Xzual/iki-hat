package dev.ikihat.mobile;

import android.content.Context;
import android.graphics.*;
import android.graphics.drawable.*;
import android.view.View;
import android.os.SystemClock;

/** Precomputed gradients. No bitmap capture, blur layer, or permanent animation loop. */
final class Glass {
    private Glass(){}
    static GradientDrawable panel(boolean dark,int radius,int stroke,boolean hero){
        int[] colors=dark
            ? hero? new int[]{0xdc134a58,0xd4112947,0xe3152547}:new int[]{0xd51b344f,0xe00d1e36,0xdf122542}
            : hero? new int[]{0xcaffffff,0x97e6fbff,0xd8f5f7ff}:new int[]{0xf4ffffff,0xcbf9fcff,0xddedf3ff};
        GradientDrawable g=new GradientDrawable(GradientDrawable.Orientation.TL_BR,colors);
        g.setCornerRadius(radius);
        g.setStroke(stroke,dark?(hero?0x8095e8ed:0x4c8db6da):0xfaffffff);
        return g;
    }
    static Drawable button(boolean dark,boolean filled,int radius,int stroke){
        GradientDrawable g;
        if(filled){
            g=new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,dark?
                new int[]{0xff9affea,0xff62eac6,0xff49d6b6}:new int[]{0xff008876,0xff007666,0xff006154});
            g.setStroke(stroke,dark?0xffb4ffef:0xff169988);
            g.setCornerRadius(radius);
        }else{
            g=new GradientDrawable(GradientDrawable.Orientation.TL_BR,dark?
                new int[]{0x9919394f,0x99132541}:new int[]{0xc7ffffff,0xcfecf6fd});
            g.setStroke(stroke,dark?0x5685c4d2:0xaec4ddeb);g.setCornerRadius(radius);
        }
        return new RippleDrawable(android.content.res.ColorStateList.valueOf(filled?0x37000000:0x3884bcec),g,null);
    }
    static final class Sky extends Drawable {
        final boolean dark;
        final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        Shader base,glow,halo,silk,edge,light;
        final Path ribbon=new Path(),rim=new Path(),second=new Path();
        Sky(boolean night){dark=night;}
        protected void onBoundsChange(Rect bounds){
            float w=bounds.width(),h=bounds.height();
            if(w<1||h<1)return;
            float a=Math.min(w,h*.56f);
            base=new LinearGradient(0,0,w*.6f,h,dark?new int[]{0xff09162d,0xff071122,0xff06101e,0xff0a1830}:
                new int[]{0xffe9f3ff,0xffe1ecff,0xfff4faff,0xffdceafb},null,Shader.TileMode.CLAMP);
            glow=new RadialGradient(w*.85f,a*.13f,a*.78f,dark?0x822e56c9:0x77a795ff,0x0013569a,Shader.TileMode.CLAMP);
            halo=new RadialGradient(w*.18f,a*.39f,a*.6f,dark?0x6613898c:0x8854e7de,0x0000b4b4,Shader.TileMode.CLAMP);
            silk=new LinearGradient(0,0,w,0,new int[]{0x106267ee,0x444affef,0x9712c4de,0x64737cff,0x0e458fdb},null,Shader.TileMode.CLAMP);
            edge=new LinearGradient(0,0,w,0,new int[]{0x00369cde,0x8ce4ffff,0xe886ffef,0x00787fff},null,Shader.TileMode.CLAMP);
            light=new RadialGradient(w*.62f,a*.135f,a*.26f,dark?0x953be6fe:0x9841ebfe,0x0009daca,Shader.TileMode.CLAMP);
            rim.reset();rim.moveTo(-w*.1f,a*.18f);rim.cubicTo(w*.47f,a*.65f,w*.63f,-a*.13f,w*1.2f,a*.095f);
            ribbon.set(rim);ribbon.cubicTo(w*.76f,-a*.15f,w*.54f,a*.80f,-w*.1f,a*.18f);ribbon.close();
            second.reset();second.moveTo(-w*.1f,a*.62f);second.cubicTo(w*.28f,-a*.3f,w*.74f,a*.69f,w*1.1f,a*.22f);
            second.cubicTo(w*.64f,a*.83f,w*.13f,-a*.32f,-w*.1f,a*.65f);second.close();
        }
        public void draw(Canvas c){
            if(base==null)return;
            p.setStyle(Paint.Style.FILL);
            p.setShader(base);c.drawRect(getBounds(),p);
            p.setShader(glow);c.drawRect(getBounds(),p);
            p.setShader(halo);c.drawRect(getBounds(),p);
            p.setShader(silk);c.drawPath(second,p);c.drawPath(ribbon,p);
            p.setShader(light);c.drawPath(ribbon,p);
            p.setStyle(Paint.Style.STROKE);p.setShader(edge);
            for(int k=5;k>0;k--){
                p.setAlpha(k==1?245:9);p.setStrokeWidth(k==1?1.7f:k*k*1.6f);c.drawPath(rim,p);
            }
            p.setAlpha(255);
        }
        public int getOpacity(){return PixelFormat.OPAQUE;}
        public void setAlpha(int alpha){p.setAlpha(alpha);}
        public void setColorFilter(ColorFilter f){p.setColorFilter(f);}
    }
    static final class Chart extends View {
        private final float[][] points=new float[2][32];
        private final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path line=new Path();
        private final int[] colors;
        private final float unit;
        private long time=-1;
        private int length;
        Chart(Context c,boolean dark){
            super(c);unit=getResources().getDisplayMetrics().density;
            colors=dark?new int[]{0xff66ffcf,0xffa2aeff}:new int[]{0xff00796c,0xff5856bf};
            p.setStrokeCap(Paint.Cap.ROUND);p.setStrokeJoin(Paint.Join.ROUND);
            setContentDescription("VPN indirme hızı grafiği. Telefon yeşil, USB mor.");
        }
        void sample(boolean live,float phone,float usb){
            sampleAt(live,phone,usb,SystemClock.elapsedRealtime());
        }
        void sampleAt(boolean live,float phone,float usb,long now){
            if(!live||now-time>5000){length=0;time=-1;}
            if(!live){setVisibility(GONE);return;}
            setVisibility(VISIBLE);
            if(time>=0&&now-time<850)return;
            time=now;
            if(length==points[0].length){
                length--;
                for(float[] a:points)System.arraycopy(a,1,a,0,length);
            }
            points[0][length]=Math.max(0,phone);
            points[1][length++]=Math.max(0,usb);
            invalidate();
        }
        protected void onDraw(Canvas c){
            if(length==0)return;
            float max=.05f;
            for(float[] a:points)for(int i=0;i<length;i++)max=Math.max(max,a[i]);
            float right=getWidth()-4*unit,h=getHeight()-5*unit;
            float dx=(right-4*unit)/Math.max(7,length-1);
            p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(unit*.65f);p.setColor(0x405c8fbe);
            for(int i=0;i<3;i++)c.drawLine(0,h-(h-5*unit)*i/2,right,h-(h-5*unit)*i/2,p);
            for(int j=1;j>=0;j--){
                float y=0;line.reset();
                for(int i=0;i<length;i++){
                    float x=right-(length-1-i)*dx;
                    float next=h-points[j][i]/max*(h-unit*5);
                    if(i==0)line.moveTo(x,next);
                    else line.cubicTo(x-dx*.55f,y,x-dx*.45f,next,x,next);
                    y=next;
                }
                p.setColor(colors[j]);p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(2.2f*unit);
                c.drawPath(line,p);p.setStyle(Paint.Style.FILL);c.drawCircle(right,y,3*unit,p);
            }
        }
    }
}
