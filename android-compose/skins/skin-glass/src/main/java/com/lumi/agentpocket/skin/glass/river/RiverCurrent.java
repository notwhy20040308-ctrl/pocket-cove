package com.lumi.agentpocket.skin.glass.river;

import java.util.Random;
import static java.lang.Math.*;

/** Fixed particle lanes and a bounded set of local disturbances, in viewport pixels. */
public final class RiverCurrent {
    public interface Ink {
        void dot(float x, float y, float radius, int color);
        void stroke(float x, float y, float x2, float y2, float width, int color);
    }

    private static final int COUNT = 190, WAVES = 4;
    private final float[] phase = new float[COUNT], rate = new float[COUNT], lane = new float[COUNT];
    private final float[] x = new float[WAVES], y = new float[WAVES], born = new float[WAVES];
    private final int[] stars;
    private final boolean night;
    private int next;
    private float flow, time;

    public RiverCurrent(boolean night) {
        this.night = night;
        stars = night ? new int[]{0xa4edff,0xfafaff,0xbee1ff,0xd6c0ff,0xffdfbd}
                      : new int[]{0x346fc4,0xffffff,0x4665c8,0x8b61bf,0xffffff};
        Random random = new Random(93405);
        for (int i=0;i<COUNT;i++) {
            phase[i] = random.nextFloat();
            rate[i] = .016f + random.nextFloat()*.048f;
            lane[i] = (float)random.nextGaussian()*.82f;
        }
        for (int i=0;i<WAVES;i++) born[i] = -5;
    }

    public void advance(float elapsed, boolean reading) {
        float dt = min(.1f,max(0,elapsed));
        flow += dt * (reading ? .39f : 1f);
        time += dt;
    }

    public void ripple(float px, float py, boolean start, float scale) {
        int previous = (next+WAVES-1)%WAVES;
        if (!start && (time-born[previous]<.12f ||
            hypot(px-x[previous],py-y[previous])<scale*25)) return;
        x[next]=px;
        y[next]=py;
        born[next]=time;
        next=(next+1)%WAVES;
    }

    public void clearRipples() {
        for (int i=0;i<WAVES;i++) born[i] = -5;
    }

    public boolean rippling() {
        return time-born[(next+WAVES-1)%WAVES] < 1.45f;
    }

    private static int color(int rgb, float strength) {
        return rgb | (min(255,max(0,(int)(strength*255))) << 24);
    }

    public void draw(Ink ink, float width, float height, boolean reading, boolean still) {
        float span = min(width,height);
        float unit = span/410f;
        float intensity = (reading ? .55f : 1f) * (night ? 1f : .92f);
        int count = reading ? 105 : COUNT;
        // Small moving concentrations of light trace individual filaments, fading at both ends.
        if (!still && !reading) for (int k=0;k<4;k++) {
            float head = (k*.257f+flow*(.045f+k*.007f))%1.2f-.06f;
            double seed = -.56+k*.36;
            for (int j=0;j<17;j++) {
                double u = head-j*.0028;
                double v = RiverLight.lane(u,seed);
                float px = (float)((height>=width ? v : u)*width);
                float py = (float)((height>=width ? u : v)*height);
                float a = 1-j/17f;
                int tint = stars[k];
                ink.dot(px,py,unit*(2.5f+3*a),color(tint,a*a*.084f));
                ink.dot(px,py,unit*(.5f+.93f*a),color(tint,a*a*.8f));
            }
        }
        for (int i=0;i<count;i++) {
            float t = (phase[i]+flow*rate[i])%1f;
            float u = t*1.10f-.05f;
            float v = (float)RiverLight.lane(u,lane[i]);
            float px = (height>=width ? v : u)*width, py = (height>=width ? u : v)*height;
            float response = 0;
            if (!still) for (int j=0;j<WAVES;j++) {
                float age = time-born[j];
                if (age>=1.45f) continue;
                float dx = px-x[j], dy = py-y[j];
                float distance = max(1f,(float)sqrt(dx*dx+dy*dy));
                float wave = (distance - front(age)*span)/(span*.036f);
                if (abs(wave)>3.5f) continue;
                float pulse = (1-age/1.45f)/(1+wave*wave);
                float displacement = unit*14*pulse*((float)sin(wave*1.9f)+.35f)/distance;
                px+=dx*displacement;
                py+=dy*displacement;
                response+=pulse;
            }
            float shimmer = .68f+.32f*(float)sin(i*9.17 + flow*(1.2+rate[i]*25));
            float alpha = min(1f,intensity*shimmer+response*.6f);
            float r = unit*(i%11==0 ? 1.56f : i%4==0 ? 1.03f : .69f)*(1+.38f*response);
            int tint = stars[i%stars.length];
            if (i%4==0 || response>.2f) {
                ink.dot(px,py,5.4f*r,color(tint,alpha*.062f));
                ink.dot(px,py,2.45f*r,color(tint,alpha*.18f));
            }
            if (!still && i%6==0 && response<.1f) {
                float tail = u-rate[i]*(reading ? .056f : .16f);
                float side = (float)RiverLight.lane(tail,lane[i]);
                ink.stroke(px,py,(height>=width ? side : tail)*width,
                    (height>=width ? tail : side)*height,unit*.76f,color(tint,alpha*.37f));
            }
            if (i%17==0) {
                float arm = r*(1.1f+2.3f*shimmer);
                ink.stroke(px-arm,py,px+arm,py,.49f*unit,color(tint,.8f*alpha));
                ink.stroke(px,py-arm*1.5f,px,py+arm*1.5f,.51f*unit,color(tint,.75f*alpha));
            }
            ink.dot(px,py,r,color(tint,alpha));
        }
        if (still) return;
        for (int j=0;j<WAVES;j++) {
            float age = time-born[j];
            if (age>=1.45f) continue;
            float fade = 1-age/1.45f;
            float reach = front(age)*span;
            for (int i=0;i<66;i++) {
                double angle = i*2.399963 + age*.35;
                float radius = reach*(1-.040f*(i%6)) + unit*2*(float)cos(i*7.21);
                float px=x[j]+radius*(float)cos(angle), py=y[j]+radius*(float)sin(angle);
                float a = fade*(reading ? .56f : .88f)*(1-.13f*(i%5));
                int tint = stars[i%stars.length];
                ink.dot(px,py,unit*(.6f+fade*(i%3)*.52f),color(tint,a));
                if (i%3==0) ink.dot(px,py,unit*3.1f,color(tint,a*.13f));
            }
            for (int i=0;i<2;i++) {
                float lastX=0,lastY=0;
                for (int k=0;k<=64;k++) {
                    double angle = k*RiverLight.TWO_PI/64;
                    float r = reach*(1-i*.19f) + (float)sin(angle*4-age*4)*unit*1.4f;
                    float px=x[j]+r*(float)cos(angle),py=y[j]+r*(float)sin(angle);
                    float a=fade*fade*(.27f+.16f*(float)sin(angle*3+age*4))*(reading?.62f:1f);
                    if (k>0) ink.stroke(lastX,lastY,px,py,unit*(i==0?.86f:.53f),color(stars[i*2],a));
                    lastX=px;
                    lastY=py;
                }
            }
        }
    }

    private static float front(float age) {
        float t = age/1.45f;
        return .012f+.34f*t*(2-t);
    }
}
