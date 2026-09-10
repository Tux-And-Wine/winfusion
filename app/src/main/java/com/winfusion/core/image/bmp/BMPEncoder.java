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
     * @param bitmap     源位图，不能为 null
     * @param outputFile 目标 BMP 文件
     * @return 写入成功返回 true
     */
    public static boolean encode(@NonNull Bitmap bitmap, @NonNull File outputFile) {
        int width = bitmap.getWidth();
        int height = bitmap.getHeight();
        if (width <= 0 || height <= 0)
            return false;

        int[] pixels = new int[width * height];
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height);

        int extraBytes = width % 4;
        int rowBytes = 3 * width + extraBytes;
        int imageSize = height * rowBytes;

        ByteBuffer buffer = ByteBuffer.allocate(DATA_OFFSET + imageSize)
                .order(ByteOrder.LITTLE_ENDIAN);

        // BITMAPFILEHEADER
        buffer.put(BMPConstants.BMPFileHeader);
        buffer.putInt(DATA_OFFSET + imageSize);
        buffer.putInt(0);
        buffer.putInt(DATA_OFFSET);

        // BITMAPINFOHEADER
        buffer.putInt(BMPConstants.DIBHeaderSize);
        buffer.putInt(width);
        buffer.putInt(height);
        buffer.putShort((short) 1);                 // planes
        buffer.putShort((short) 24);                // bit count
        buffer.putInt(BMPConstants.BI_RGB);
        buffer.putInt(imageSize);
        buffer.putInt(0);                           // horizontal resolution
        buffer.putInt(0);                           // vertical resolution
        buffer.putInt(0);                           // colors used
        buffer.putInt(0);                           // colors important

        // 像素数据：BMP 自底向上，BGR 顺序
        for (int y = height - 1, i = 0; y >= 0; y--) {
            for (int x = 0; x < width; x++) {
                int offset = DATA_OFFSET + y * rowBytes + x * 3;
                int pixel = pixels[i++];
                buffer.put(offset, (byte) Color.blue(pixel));
                buffer.put(offset + 1, (byte) Color.green(pixel));
                buffer.put(offset + 2, (byte) Color.red(pixel));
            }
            if (extraBytes > 0) {
                int fillOffset = DATA_OFFSET + y * rowBytes + width * 3;
                for (int j = fillOffset; j < fillOffset + extraBytes; j++)
                    buffer.put(j, (byte) 255);
            }
        }

        try (FileOutputStream fos = new FileOutputStream(outputFile)) {
            fos.write(buffer.array());
            return true;
        } catch (IOException e) {
            return false;
        }
    }
}
