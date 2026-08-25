package com.winfusion.adapter.common;

public abstract class ItemClickCallback implements ItemCallback {

    public abstract void onClick(int position);

    public boolean onLongClick(int position) {
        return false;
    }

    public void onSelected(int position) {
        // do nothing
    }
}
