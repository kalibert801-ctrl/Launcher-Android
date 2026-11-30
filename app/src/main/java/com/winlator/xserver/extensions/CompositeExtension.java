package com.winlator.xserver.extensions;

import static com.winlator.xserver.XClientRequestHandler.RESPONSE_CODE_SUCCESS;

import com.winlator.xconnector.XInputStream;
import com.winlator.xconnector.XOutputStream;
import com.winlator.xconnector.XStreamLock;
import com.winlator.xserver.Window;
import com.winlator.xserver.XClient;
import com.winlator.xserver.XDebug;
import com.winlator.xserver.errors.XRequestError;

import java.io.IOException;

/**
 * AleksOS: расширение Composite (как в Xorg).
 *
 * Wine рисует OpenGL в окне, у которого есть дочерние окна (так устроены окна Qt с 3D, редакторы,
 * эмуляторы), через отдельное X-окно, «перенаправленное» Composite: само на экран оно не выводится,
 * а после каждого кадра Wine копирует его содержимое (XCopyArea) в окно программы. Без Composite Wine
 * пишет «XComposite is not available, using GLXPixmap hack», и такое окно у нас было чёрным.
 *
 * Здесь только то, что нужно Wine: QueryVersion, Redirect/UnredirectWindow (флаг у окна, рисовать
 * его не надо) и ответ на GetOverlayWindow, чтобы клиент не ждал вечно. Ошибок не шлём: на
 * неожиданную ошибку X Wine завершает программу.
 */
public class CompositeExtension implements Extension {
    public static final byte MAJOR_OPCODE = -105;

    private static abstract class ClientOpcodes {
        private static final byte QUERY_VERSION = 0;
        private static final byte REDIRECT_WINDOW = 1;
        private static final byte UNREDIRECT_WINDOW = 3;
        private static final byte GET_OVERLAY_WINDOW = 7;
    }

    @Override
    public String getName() {
        return "Composite";
    }

    @Override
    public byte getMajorOpcode() {
        return MAJOR_OPCODE;
    }

    @Override
    public byte getFirstErrorId() {
        return 0;
    }

    @Override
    public byte getFirstEventId() {
        return 0;
    }

    private static void queryVersion(XClient client, XOutputStream outputStream) throws IOException {
        client.skipRequest();   // версия, которую знает клиент
        try (XStreamLock lock = outputStream.lock()) {
            outputStream.writeByte(RESPONSE_CODE_SUCCESS);
            outputStream.writeByte((byte)0);
            outputStream.writeShort(client.getSequenceNumber());
            outputStream.writeInt(0);
            outputStream.writeInt(0);   // major
            outputStream.writeInt(4);   // minor
            outputStream.writePad(16);
        }
    }

    private static void redirectWindow(XClient client, XInputStream inputStream, boolean redirect) throws IOException {
        int windowId = inputStream.readInt();
        client.skipRequest();   // режим обновления (manual/automatic) и выравнивание
        Window window = client.xServer.windowManager.getWindow(windowId);
        if (window == null || window.isRedirected() == redirect) return;
        window.setRedirected(redirect);
        if (redirect) XDebug.log("Composite: окно " + window.getWidth() + "x" + window.getHeight() + " перенаправлено");
        client.xServer.windowManager.notifyRedirectChanged(window);
    }

    private static void getOverlayWindow(XClient client, XOutputStream outputStream) throws IOException {
        client.skipRequest();
        try (XStreamLock lock = outputStream.lock()) {
            outputStream.writeByte(RESPONSE_CODE_SUCCESS);
            outputStream.writeByte((byte)0);
            outputStream.writeShort(client.getSequenceNumber());
            outputStream.writeInt(0);
            outputStream.writeInt(client.xServer.windowManager.rootWindow.id);
            outputStream.writePad(20);
        }
    }

    @Override
    public void handleRequest(XClient client, XInputStream inputStream, XOutputStream outputStream) throws IOException, XRequestError {
        switch (client.getRequestData()) {
            case ClientOpcodes.QUERY_VERSION:
                queryVersion(client, outputStream);
                break;
            case ClientOpcodes.REDIRECT_WINDOW:
                redirectWindow(client, inputStream, true);
                break;
            case ClientOpcodes.UNREDIRECT_WINDOW:
                redirectWindow(client, inputStream, false);
                break;
            case ClientOpcodes.GET_OVERLAY_WINDOW:
                getOverlayWindow(client, outputStream);
                break;
            default:
                // RedirectSubwindows, NameWindowPixmap и др. Wine не нужны — просто пропускаем
                client.skipRequest();
                break;
        }
    }
}
