package io.github.harryzhou2000.codex;

import android.graphics.Bitmap;
import android.os.ParcelFileDescriptor;

interface IPdfPreview {
    int open(in ParcelFileDescriptor input);
    Bitmap render(int index, int width);
}
