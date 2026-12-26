package com.brunoSantos.wallet_app.imports.requests;

public record ImportColumns(int direction, int date, int type, int product, int quantity, int price) {
    public boolean isMovement() {
        return direction >= 0;
    }
}
