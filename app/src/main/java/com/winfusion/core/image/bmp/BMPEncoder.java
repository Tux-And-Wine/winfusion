package com.winfusion.core.image.bmp;

import android.graphics.Bitmap;
import android.graphics.Color;

import androidx.annotation.NonNull;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * BMP 编码器。
 * <p>
 * 把 Android {@link Bitmap} 编码为 24 位 BMP 文件（Windows BITMAPINFOHEADER，
 * {@link BMPConstants#BI_RGB}，自底向上，每行按 4 字节对齐）。
 * </p>
 * <p>
 * Wine 的桌面壁纸只支持 BMP，因此用户选择的 PNG/JPEG 壁纸需要先经过本类转换。
 * </p>
 */
public final class BMPEncoder {

    private static final int DATA_OFFSET =
            BMPConstants.BMPFileHeaderSize + BMPConstants.DIBHeaderSize;

    private BMPEncoder() {
    }

    /**
     * 编码为 24 位 BMP 文件。
     *
     * <p>逐行写入，不把整张图展开成像素数组 + 文件缓冲：那个写法每像素要占 11 字节
     * （Bitmap 4 + {@code int[]} 4 + BMP 缓冲 3），1080p 就是 22MB、4K 是 91MB，
     * 壁纸一旦跟着桌面分辨率走，这里就是第一个撑爆的地方。逐行写之后额外内存只有
     * 两行（{@code int[]} 与 BGR 字节），跟分辨率无关。</p>
     *
     * @param bitmap     源位图，不能为 null
     * @param outputFile 目标 BMP 文件
     * @return 写入成功返回 true
     */
    public static boolean encode(@NonNull Bitmap bitmap, @NonNull File outputFile) {
        int width = bitmap.getWidth();
        int height = bitmap.getHeight();
        if (width <= 0 || height <= 0)
            return false;

        int extraBytes = width % 4;
        int rowBytes = 3 * width + extraBytes;
        int imageSize = height * rowBytes;

        try (FileOutputStream fos = new FileOutputStream(outputFile)) {
            fos.write(createHeader(width, height, imageSize));

            int[] rowPixels = new int[width];
            byte[] rowBuffer = new byte[rowBytes];
            // 像素数据：BMP 自底向上，BGR 顺序
            for (int y = height - 1; y >= 0; y--) {
                bitmap.getPixels(rowPixels, 0, width, 0, y, width, 1);
                for (int x = 0; x < width; x++) {
                    int pixel = rowPixels[x];
                    int offset = x * 3;
                    rowBuffer[offset] = (byte) Color.blue(pixel);
                    rowBuffer[offset + 1] = (byte) Color.green(pixel);
                    rowBuffer[offset + 2] = (byte) Color.red(pixel);
                }
                for (int j = width * 3; j < rowBytes; j++)
                    rowBuffer[j] = (byte) 255;
                fos.write(rowBuffer);
            }
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * 生成 BMP 文件头与 DIB 头（共 {@link #DATA_OFFSET} 字节）。
     */
    @NonNull
    private static byte[] createHeader(int width, int height, int imageSize) {
        return ByteBuffer.allocate(DATA_OFFSET)
                .order(ByteOrder.LITTLE_ENDIAN)
                // BITMAPFILEHEADER
                .put(BMPConstants.BMPFileHeader)
                .putInt(DATA_OFFSET + imageSize)
                .putInt(0)
                .putInt(DATA_OFFSET)
                // BITMAPINFOHEADER
                .putInt(BMPConstants.DIBHeaderSize)
                .putInt(width)
                .putInt(height)
                .putShort((short) 1)                // planes
                .putShort((short) 24)               // bit count
                .putInt(BMPConstants.BI_RGB)
                .putInt(imageSize)
                .putInt(0)                          // horizontal resolution
                .putInt(0)                          // vertical resolution
                .putInt(0)                          // colors used
                .putInt(0)                          // colors important
                .array();
    }
}
