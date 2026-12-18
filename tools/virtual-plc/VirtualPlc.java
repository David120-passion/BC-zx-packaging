import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.table.DefaultTableModel;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.GridLayout;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class VirtualPlc {

    public static void main(String[] args) throws Exception {
        int port = 502;
        boolean headless = false;
        for (int i = 0; i < args.length; i++) {
            if ("--port".equals(args[i]) && i + 1 < args.length) {
                port = Integer.parseInt(args[++i]);
            } else if ("--headless".equals(args[i])) {
                headless = true;
            }
        }
        ModbusServer server = new ModbusServer();
        if (headless) {
            server.start(port);
            Runtime.getRuntime().addShutdownHook(new Thread(server::stop));
            System.out.println("虚拟 PLC 已启动：127.0.0.1:" + server.port());
            Thread.currentThread().join();
            return;
        }
        int selectedPort = port;
        SwingUtilities.invokeLater(() -> {
            VirtualPlcFrame frame = new VirtualPlcFrame(server, selectedPort);
            frame.setVisible(true);
        });
    }

    private static final class VirtualPlcFrame extends JFrame {
        private final ModbusServer server;
        private final JTextField port = new JTextField(6);
        private final JButton start = new JButton("启动虚拟 PLC");
        private final JButton stop = new JButton("停止");
        private final JLabel status = new JLabel("未启动");
        private final JTextField writeAddress = new JTextField("100", 7);
        private final JTextField writeValue = new JTextField("0", 8);
        private final DefaultTableModel model = new DefaultTableModel(new String[]{"点位", "数值（双击编辑）", "说明"}, 0) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return column == 1 && server.isRunning();
            }
        };
        private boolean refreshing;

        private VirtualPlcFrame(ModbusServer server, int defaultPort) {
            super("本地虚拟 PLC · Modbus TCP");
            this.server = server;
            port.setText(Integer.toString(defaultPort));
            setDefaultCloseOperation(DISPOSE_ON_CLOSE);
            setSize(820, 680);
            setLocationRelativeTo(null);
            buildUi();
            addWindowListener(new WindowAdapter() {
                @Override
                public void windowClosed(WindowEvent e) {
                    server.stop();
                }
            });
        }

        private void buildUi() {
            JPanel connection = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 8));
            connection.add(new JLabel("监听地址：127.0.0.1"));
            connection.add(new JLabel("端口"));
            connection.add(port);
            start.addActionListener(e -> startServer());
            stop.addActionListener(e -> stopServer());
            stop.setEnabled(false);
            connection.add(start);
            connection.add(stop);
            connection.add(status);

            JLabel mapping = new JLabel("MW 地址与真实 PLC 一致：MW100 = Modbus 地址100，不使用400101，也不减1；支持03/06/16功能码");
            JLabel settings = new JLabel("上位机系统配置：主机127.0.0.1，端口与这里一致，站号1，启用PLC通信");
            JPanel help = new JPanel(new GridLayout(2, 1));
            help.setBorder(BorderFactory.createEmptyBorder(4, 10, 4, 10));
            help.add(mapping);
            help.add(settings);

            JPanel north = new JPanel(new BorderLayout());
            north.add(connection, BorderLayout.NORTH);
            north.add(help, BorderLayout.SOUTH);
            add(north, BorderLayout.NORTH);

            for (int address = 100; address <= 119; address++) {
                model.addRow(new Object[]{"MW" + address, 0, address == 107 ? "视觉结果" : "保持寄存器"});
            }
            for (int address = 200; address <= 219; address++) {
                model.addRow(new Object[]{"MW" + address, 0, address == 205 ? "MES写入结果" : "保持寄存器"});
            }
            JTable table = new JTable(model);
            table.setRowHeight(25);
            model.addTableModelListener(e -> {
                if (refreshing || e.getColumn() != 1 || !server.isRunning()) {
                    return;
                }
                int row = e.getFirstRow();
                int address = Integer.parseInt(model.getValueAt(row, 0).toString().substring(2));
                try {
                    int value = value(model.getValueAt(row, 1).toString(), "寄存器值");
                    server.writeSingleRegister(address, value);
                    model.setValueAt(value, row, 1);
                    status.setText("已写入 MW" + address + "=" + value + " · 127.0.0.1:" + server.port());
                } catch (Exception ex) {
                    showError(ex);
                    refreshTable();
                }
            });
            add(new JScrollPane(table), BorderLayout.CENTER);

            JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 10));
            actions.add(new JLabel("MW"));
            actions.add(writeAddress);
            actions.add(new JLabel("值"));
            actions.add(writeValue);
            JButton write = new JButton("写入真实地址");
            write.addActionListener(e -> writeRegister());
            actions.add(write);
            JButton refresh = new JButton("刷新显示");
            refresh.addActionListener(e -> refreshTable());
            actions.add(refresh);
            JButton reset = new JButton("一键复原");
            reset.addActionListener(e -> resetRegisters());
            actions.add(reset);
            add(actions, BorderLayout.SOUTH);
        }

        private void startServer() {
            try {
                int selectedPort = value(port.getText(), "端口");
                if (selectedPort < 1 || selectedPort > 65535) {
                    throw new IllegalArgumentException("端口必须在 1–65535 之间");
                }
                server.start(selectedPort);
                port.setEnabled(false);
                start.setEnabled(false);
                stop.setEnabled(true);
                status.setText("运行中 · 127.0.0.1:" + server.port());
                refreshTable();
            } catch (Exception e) {
                showError(e);
            }
        }

        private void stopServer() {
            server.stop();
            port.setEnabled(true);
            start.setEnabled(true);
            stop.setEnabled(false);
            status.setText("已停止");
        }

        private void writeRegister() {
            if (!server.isRunning()) {
                JOptionPane.showMessageDialog(this, "请先启动虚拟 PLC", "尚未启动", JOptionPane.WARNING_MESSAGE);
                return;
            }
            try {
                int address = value(writeAddress.getText(), "MW 地址");
                if (address < 0 || address > 65535) {
                    throw new IllegalArgumentException("MW 地址必须在 0–65535 之间");
                }
                int value = value(writeValue.getText(), "寄存器值");
                server.writeSingleRegister(address, value);
                status.setText("已写入 MW" + address + "=" + value + " · 127.0.0.1:" + server.port());
                refreshTable();
            } catch (Exception e) {
                showError(e);
            }
        }

        private void resetRegisters() {
            server.resetRegisters();
            refreshTable();
            status.setText("已复原：全部 65536 个寄存器已清零");
        }

        private void refreshTable() {
            if (!server.isRunning()) {
                return;
            }
            refreshing = true;
            try {
                for (int row = 0; row < model.getRowCount(); row++) {
                    int address = Integer.parseInt(model.getValueAt(row, 0).toString().substring(2));
                    model.setValueAt(server.readHoldingRegisters(address, 1)[0], row, 1);
                }
            } finally {
                refreshing = false;
            }
        }

        private void showError(Exception e) {
            String message = e.getMessage() == null ? e.toString() : e.getMessage();
            JOptionPane.showMessageDialog(this, message, "虚拟 PLC", JOptionPane.ERROR_MESSAGE);
        }

        private static int value(String text, String name) {
            try {
                int value = Integer.parseInt(text.trim());
                if ("寄存器值".equals(name) && (value < 0 || value > 65535)) {
                    throw new IllegalArgumentException("寄存器值必须在 0–65535 之间");
                }
                return value;
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException(name + "必须为整数");
            }
        }
    }

    private static final class ModbusServer implements AutoCloseable {
        private final int[] registers = new int[65536];
        private final Object registerLock = new Object();
        private final Set<Socket> clients = ConcurrentHashMap.newKeySet();
        private volatile ServerSocket server;
        private ExecutorService acceptExecutor;
        private ExecutorService clientExecutor;

        private synchronized void start(int port) throws IOException {
            if (isRunning()) {
                return;
            }
            ServerSocket listener = new ServerSocket();
            try {
                listener.setReuseAddress(true);
                listener.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), port));
                server = listener;
                acceptExecutor = Executors.newSingleThreadExecutor(r -> daemon(r, "virtual-plc-accept"));
                clientExecutor = Executors.newCachedThreadPool(r -> daemon(r, "virtual-plc-client"));
                acceptExecutor.execute(this::acceptLoop);
            } catch (IOException | RuntimeException e) {
                listener.close();
                server = null;
                throw e;
            }
        }

        private boolean isRunning() {
            ServerSocket current = server;
            return current != null && !current.isClosed();
        }

        private int port() {
            ServerSocket current = server;
            return current == null ? -1 : current.getLocalPort();
        }

        private int[] readHoldingRegisters(int address, int count) {
            validateRange(address, count);
            synchronized (registerLock) {
                int[] values = new int[count];
                System.arraycopy(registers, address, values, 0, count);
                return values;
            }
        }

        private void writeSingleRegister(int address, int value) {
            validateAddress(address);
            validateValue(value);
            synchronized (registerLock) {
                registers[address] = value;
            }
        }

        private void resetRegisters() {
            synchronized (registerLock) {
                java.util.Arrays.fill(registers, 0);
            }
        }

        private void writeMultipleRegisters(int address, int[] values) {
            if (values == null || values.length < 1 || values.length > 123) {
                throw new IllegalArgumentException("寄存器数量必须在 1–123 之间");
            }
            validateRange(address, values.length);
            synchronized (registerLock) {
                for (int i = 0; i < values.length; i++) {
                    validateValue(values[i]);
                    registers[address + i] = values[i];
                }
            }
        }

        private void acceptLoop() {
            ServerSocket current = server;
            while (current != null && !current.isClosed()) {
                try {
                    Socket client = current.accept();
                    clients.add(client);
                    clientExecutor.execute(() -> handleClient(client));
                } catch (IOException e) {
                    if (current == server && !current.isClosed()) {
                        continue;
                    }
                    break;
                }
            }
        }

        private void handleClient(Socket client) {
            try (client) {
                DataInputStream input = new DataInputStream(client.getInputStream());
                OutputStream output = client.getOutputStream();
                while (!client.isClosed()) {
                    Frame frame = readFrame(input);
                    byte[] response = response(frame.pdu());
                    ByteArrayOutputStream packet = new ByteArrayOutputStream();
                    writeShort(packet, frame.transactionId());
                    writeShort(packet, 0);
                    writeShort(packet, response.length + 1);
                    packet.write(frame.unitId());
                    packet.write(response);
                    output.write(packet.toByteArray());
                    output.flush();
                }
            } catch (IOException ignored) {
            } finally {
                clients.remove(client);
            }
        }

        private static Frame readFrame(DataInputStream input) throws IOException {
            int transactionId = input.readUnsignedShort();
            int protocolId = input.readUnsignedShort();
            int length = input.readUnsignedShort();
            if (protocolId != 0 || length < 2 || length > 254) {
                throw new IOException("非法 Modbus TCP 帧头");
            }
            int unitId = input.readUnsignedByte();
            byte[] pdu = input.readNBytes(length - 1);
            if (pdu.length != length - 1 || pdu.length == 0) {
                throw new EOFException("Modbus PDU 不完整");
            }
            return new Frame(transactionId, unitId, pdu);
        }

        private byte[] response(byte[] pdu) {
            int function = pdu[0] & 0xFF;
            try {
                return switch (function) {
                    case 3 -> readRegisters(pdu);
                    case 6 -> writeSingle(pdu);
                    case 16 -> writeMultiple(pdu);
                    default -> error(function, 1);
                };
            } catch (IllegalArgumentException | ArrayIndexOutOfBoundsException e) {
                return error(function, 3);
            }
        }

        private byte[] readRegisters(byte[] pdu) {
            requireLength(pdu, 5);
            int address = unsignedShort(pdu, 1);
            int count = unsignedShort(pdu, 3);
            if (count < 1 || count > 125 || address + count > registers.length) {
                return error(3, 2);
            }
            int[] values = readHoldingRegisters(address, count);
            byte[] response = new byte[2 + count * 2];
            response[0] = 3;
            response[1] = (byte) (count * 2);
            for (int i = 0; i < values.length; i++) {
                response[2 + i * 2] = (byte) (values[i] >>> 8);
                response[3 + i * 2] = (byte) values[i];
            }
            return response;
        }

        private byte[] writeSingle(byte[] pdu) {
            requireLength(pdu, 5);
            int address = unsignedShort(pdu, 1);
            int value = unsignedShort(pdu, 3);
            writeSingleRegister(address, value);
            return pdu;
        }

        private byte[] writeMultiple(byte[] pdu) {
            if (pdu.length < 10) {
                throw new IllegalArgumentException("批量写请求不完整");
            }
            int address = unsignedShort(pdu, 1);
            int count = unsignedShort(pdu, 3);
            int byteCount = pdu[5] & 0xFF;
            if (count < 1 || count > 123 || byteCount != count * 2 || pdu.length != 6 + byteCount) {
                throw new IllegalArgumentException("批量写请求长度不正确");
            }
            if (address + count > registers.length) {
                return error(16, 2);
            }
            int[] values = new int[count];
            for (int i = 0; i < count; i++) {
                values[i] = unsignedShort(pdu, 6 + i * 2);
            }
            writeMultipleRegisters(address, values);
            byte[] response = new byte[5];
            System.arraycopy(pdu, 0, response, 0, response.length);
            return response;
        }

        private static byte[] error(int function, int code) {
            return new byte[]{(byte) (function | 0x80), (byte) code};
        }

        private static void requireLength(byte[] pdu, int length) {
            if (pdu.length != length) {
                throw new IllegalArgumentException("Modbus PDU 长度不正确");
            }
        }

        private static int unsignedShort(byte[] bytes, int offset) {
            return ((bytes[offset] & 0xFF) << 8) | (bytes[offset + 1] & 0xFF);
        }

        private static void writeShort(ByteArrayOutputStream output, int value) {
            output.write(value >>> 8);
            output.write(value & 0xFF);
        }

        private static void validateRange(int address, int count) {
            if (address < 0 || address >= 65536 || count < 1 || address + count > 65536) {
                throw new IllegalArgumentException("寄存器地址超出 0–65535 范围");
            }
        }

        private static void validateAddress(int address) {
            if (address < 0 || address > 65535) {
                throw new IllegalArgumentException("寄存器地址必须在 0–65535 之间");
            }
        }

        private static void validateValue(int value) {
            if (value < 0 || value > 65535) {
                throw new IllegalArgumentException("寄存器值必须在 0–65535 之间");
            }
        }

        private static Thread daemon(Runnable task, String name) {
            Thread thread = new Thread(task, name);
            thread.setDaemon(true);
            return thread;
        }

        private synchronized void stop() {
            ServerSocket current = server;
            server = null;
            if (current != null) {
                try {
                    current.close();
                } catch (IOException ignored) {
                }
            }
            for (Socket client : clients) {
                try {
                    client.close();
                } catch (IOException ignored) {
                }
            }
            clients.clear();
            if (acceptExecutor != null) {
                acceptExecutor.shutdownNow();
            }
            if (clientExecutor != null) {
                clientExecutor.shutdownNow();
            }
            acceptExecutor = null;
            clientExecutor = null;
        }

        @Override
        public void close() {
            stop();
        }
    }

    private record Frame(int transactionId, int unitId, byte[] pdu) {
    }
}
