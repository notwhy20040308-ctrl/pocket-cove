package com.lumi.agentpocket.skin.glass.river;

import java.util.Random;
import static java.lang.Math.*;

/** Bakes the distant stars, braided filaments and blue-hour haze once, off the UI thread.
 * u runs down the long axis, v across the short one. Motion uses the same current(). */
public final class RiverLight {
    private RiverLight() {}
    static final double TWO_PI = 2 * PI;

    static double current(double u) {
        return .50 + .315 * sin(6.75 * u - .77) + .055 * sin(12.4 * u + .3);
    }

    static double width(double u) {
        return .106 + .044 * sin(12.6 * u - .75) + .021 * cos(22 * u);
    }

    static double lane(double u, double seed) {
        return current(u) + width(u) * (seed + .19 * sin(14 * u + seed * 4.1));
    }

    private static int channel(double value) { return min(255, max(0, (int)(value+.5))); }
    private static int rgb(double r, double g, double b) {
        return 0xff000000 | channel(r) << 16 | channel(g) << 8 | channel(b);
    }

    private static double bell(double d) {
        double x = 1 + d*d*.5;
        return 1 / (x*x);
    }

    private static double smooth(double x) { return x*x*(3-2*x); }

    private static double noise(float[] field, double x, double y) {
        int i = (int)floor(x), j = (int)floor(y);
        double a = smooth(x-i), b = smooth(y-j);
        int l = i & 127, r = (i+1) & 127, top = (j & 127)*128, bottom = ((j+1) & 127)*128;
        return (1-b)*((1-a)*field[top+l] + a*field[top+r])
            + b*((1-a)*field[bottom+l] + a*field[bottom+r]);
    }

    /** Destination is bounded by the host's texture budget, independently of panel resolution. */
    public static int[] bake(int w, int h, boolean night) {
        int[] pixels = new int[w*h];
        int length = max(w,h), span = min(w,h);
        Random random = new Random(572310L);
        float[] field = new float[128*128];
        for (int i=0; i<field.length; i++) field[i] = random.nextFloat() * 2 - 1;
        double[] rails = new double[21];
        double[] strength = new double[rails.length];
        for (int row=0; row<length; row++) {
            double u = (row+.5)/length;
            double center = current(u), spread = width(u);
            double teal = bell((u-.28)*7) + .85*bell((u-.93)*9);
            double mauve = bell((u-.62)*7) + .65*bell(u*11);
            double warm = bell((u-.483)*15) + .65*bell((u-.79)*15);
            for (int i=0; i<rails.length; i++) {
                double k = (i-10)*.128;
                rails[i] = lane(u,k) + .009*sin(u*25 + i);
                strength[i] = (.105+.38*bell(k*3)) * (.63+.37*sin(u*31+i*8.2)) * (i%3 == 0 ? 1 : .4);
            }
            for (int col=0; col<span; col++) {
                double v = (col+.5)/span, d = v-center;
                double n = noise(field,v*5,u*10);
                double fold = noise(field, d*14+n, u*7+n);
                double haze = .46*n + .27*fold + .16*noise(field,d*35,u*24)
                    + .085*noise(field,d*72,u*45) + .05*noise(field,v*160,u*170);
                double broad = bell((d+haze*.15)/(.22+spread))*(.84+.75*haze);
                double silk = bell((d+.037*fold)/(spread*.82))*(.80+haze*.87);
                double strands = 0;
                if (abs(d)<.35) {
                    for (int i=0; i<rails.length; i++) {
                        double delta = (v-rails[i] + .0025*haze);
                        strands += strength[i]*(.54*bell(delta/.0032)+.29*bell(delta/.012));
                    }
                }
                double dust = random.nextDouble()-.5;
                double light = silk*.72 + strands*.91;
                double island = bell((v-.13)*4)*bell((u-.26)*9) + bell((v-.97)*4)*bell((u-.81)*7);
                double grain = 2.1*dust + 8*dust*silk;
                double r = 6 + 7*island + (21+41*mauve)*broad + (44+49*warm+14*mauve)*light + grain;
                double g = 10 + 20*island + (25+38*teal)*broad + (70+17*teal+8*warm)*light + grain;
                double b = 30 + 36*island + (64+18*mauve)*broad + 114*light + grain;
                int color = night ? rgb(r,g,b) :
                    rgb(222-51*broad+24*mauve+light*59+grain,236-42*broad+17*teal-16*mauve+light*57+grain,
                        254-11*warm-13*broad+light*28+grain);
                pixels[h>=w ? row*w+col : col*w+row] = color;
            }
        }
        for (int i=0;i<4900;i++) {
            double u = random.nextDouble();
            double v = i<1350 ? random.nextDouble() : lane(u,random.nextGaussian()*.94);
            double power = pow(random.nextDouble(),5);
            double glow = (i%57==0 ? .013 : .0014+.0026*power)*span;
            double x=(h>=w?v:u)*w, y=(h>=w?u:v)*h;
            int radius = max(1,(int)ceil(glow*2));
            double intensity = (.12+.82*power)*(i<1350 ? .84 : .75);
            if (i%57==0) intensity = .64;
            for (int j=max(0,(int)y-radius);j<=min(h-1,(int)y+radius);j++) {
                for (int k=max(0,(int)x-radius);k<=min(w-1,(int)x+radius);k++) {
                    double dx=abs(k-x),dy=abs(j-y);
                    double dist = dx*dx+dy*dy;
                    double a = intensity*(.86/(1+dist*3.7)+.16*bell(sqrt(dist)/glow));
                    if (i%57==0) a += .42*bell(dx*3)*bell(dy/glow)+.23*bell(dy*3)*bell(dx/glow);
                    int c = pixels[j*w+k];
                    int red = (c>>16)&255, green=(c>>8)&255, blue=c&255;
                    pixels[j*w+k] = night ? rgb(red+178*a,green+205*a,blue+235*a) :
                        rgb(red-108*a, green-88*a,blue-31*a);
                }
            }
        }
        return pixels;
    }
}
