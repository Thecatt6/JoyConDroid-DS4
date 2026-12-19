package com.rdapps.gamepad.ds4;

/** Optional, session-local stationary bias estimate in Android rad/s. */
final class GyroBiasCalibration {
    private final double[] sum=new double[3], square=new double[3];
    private int count;
    private boolean moving;
    void add(float[] sample) {
        if(sample.length<3) {moving=true;return;}
        for(int i=0;i<3;i++) {
            double v=sample[i];
            if(!Double.isFinite(v) || Math.abs(v)>0.20) {moving=true;return;}
        }
        for(int i=0;i<3;i++) {sum[i]+=sample[i];square[i]+=sample[i]*sample[i];}
        count++;
    }
    float[] finish() {
        if(moving || count<40)return null;
        float[] bias=new float[3];
        for(int i=0;i<3;i++){
            double mean=sum[i]/count;
            double variance=Math.max(0,square[i]/count-mean*mean);
            if(variance>0.0009 || Math.abs(mean)>0.10)return null;
            bias[i]=(float)mean;
        }
        return bias;
    }
}
