import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public class BankingWebApp {

    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("dd-MMM-yyyy HH:mm:ss");

    // 1. OOP Notification Model
    static class Notification {
        private final String id;
        private final String accountNo;
        private final String channel;
        private final String severity;
        private final String message;
        private final String timestamp;

        public Notification(String id, String accountNo, String channel, String severity, String message) {
            this.id = id;
            this.accountNo = accountNo;
            this.channel = channel;
            this.severity = severity;
            this.message = message;
            this.timestamp = LocalDateTime.now().format(TIME_FMT);
        }

        public String getAccountNo() { return accountNo; }

        public String toJson() {
            return String.format(
                "{\"id\":\"%s\",\"accountNo\":\"%s\",\"channel\":\"%s\",\"severity\":\"%s\",\"message\":\"%s\",\"timestamp\":\"%s\"}",
                escape(id), escape(accountNo), escape(channel), escape(severity), escape(message), escape(timestamp)
            );
        }
    }

    // 2. OOP Transaction Record Model
    static class Transaction {
        private final String txnId;
        private final String accountNo;
        private final String type;
        private final double amount;
        private final double postBalance;
        private final String note;
        private final String timestamp;

        public Transaction(String txnId, String accountNo, String type, double amount, double postBalance, String note) {
            this.txnId = txnId;
            this.accountNo = accountNo;
            this.type = type;
            this.amount = amount;
            this.postBalance = postBalance;
            this.note = note;
            this.timestamp = LocalDateTime.now().format(TIME_FMT);
        }

        public String getAccountNo() { return accountNo; }

        public String toJson() {
            return String.format(
                "{\"txnId\":\"%s\",\"accountNo\":\"%s\",\"type\":\"%s\",\"amount\":%.2f,\"postBalance\":%.2f,\"note\":\"%s\",\"timestamp\":\"%s\"}",
                escape(txnId), escape(accountNo), escape(type), amount, postBalance, escape(note), escape(timestamp)
            );
        }
    }

    // 3. OOP Abstract Base Class: Account (with Private PIN Encapsulation)
    static abstract class Account {
        private final String accountNo;
        private final String holderName;
        private final String pin; // Strictly encapsulated, never serialized
        private final String contactChannel;
        protected double balance;

        public Account(String accountNo, String holderName, String pin, double initialBalance, String contactChannel) {
            this.accountNo = accountNo.toUpperCase();
            this.holderName = holderName;
            this.pin = pin;
            this.balance = initialBalance;
            this.contactChannel = contactChannel;
        }

        public String getAccountNo() { return accountNo; }
        public String getHolderName() { return holderName; }
        public double getBalance() { return balance; }
        public String getContactChannel() { return contactChannel; }

        public boolean verifyPin(String inputPin) {
            return this.pin != null && this.pin.equals(inputPin);
        }

        public abstract String getAccountType();
        public abstract String getRuleSummary();
        public abstract void withdraw(double amount) throws IllegalArgumentException;

        public synchronized void deposit(double amount) {
            if (amount <= 0) throw new IllegalArgumentException("Amount must be greater than zero.");
            this.balance += amount;
        }

        public String toJson() {
            return String.format(
                "{\"accountNo\":\"%s\",\"holderName\":\"%s\",\"type\":\"%s\",\"balance\":%.2f,\"channel\":\"%s\",\"rule\":\"%s\"}",
                escape(accountNo), escape(holderName), escape(getAccountType()), balance, escape(contactChannel), escape(getRuleSummary())
            );
        }
    }

    // 4A. Savings Account Subclass
    static class SavingsAccount extends Account {
        private static final double MIN_BALANCE = 1000.0;

        public SavingsAccount(String accountNo, String holderName, String pin, double initialBalance, String contactChannel) {
            super(accountNo, holderName, pin, initialBalance, contactChannel);
        }

        @Override
        public String getAccountType() { return "Savings"; }

        @Override
        public String getRuleSummary() { return "Min Bal: Rs. 1,000 | 4.0% p.a."; }

        @Override
        public synchronized void withdraw(double amount) {
            if (amount <= 0) throw new IllegalArgumentException("Amount must be greater than zero.");
            if (this.balance - amount < MIN_BALANCE) {
                throw new IllegalArgumentException("Insufficient funds: Savings account requires Rs. 1,000 minimum balance.");
            }
            this.balance -= amount;
        }
    }

    // 4B. Current Account Subclass
    static class CurrentAccount extends Account {
        private static final double OVERDRAFT_LIMIT = 25000.0;

        public CurrentAccount(String accountNo, String holderName, String pin, double initialBalance, String contactChannel) {
            super(accountNo, holderName, pin, initialBalance, contactChannel);
        }

        @Override
        public String getAccountType() { return "Current"; }

        @Override
        public String getRuleSummary() { return "Overdraft Limit: Rs. 25,000"; }

        @Override
        public synchronized void withdraw(double amount) {
            if (amount <= 0) throw new IllegalArgumentException("Amount must be greater than zero.");
            if (this.balance - amount < -OVERDRAFT_LIMIT) {
                throw new IllegalArgumentException("Overdraft limit of Rs. 25,000 exceeded.");
            }
            this.balance -= amount;
        }
    }

    // 5. OOP Banking & Session-Isolated Notification Engine
    static class BankService {
        private final Map<String, Account> accounts = new ConcurrentHashMap<>();
        private final Map<String, String> activeSessions = new ConcurrentHashMap<>(); // token -> accountNo
        private final List<Transaction> transactions = new CopyOnWriteArrayList<>();
        private final List<Notification> notifications = new CopyOnWriteArrayList<>();
        private final AtomicInteger txnCounter = new AtomicInteger(5001);
        private final AtomicInteger notifCounter = new AtomicInteger(101);

        public BankService() {
            // Seed sample accounts with private PINs
            createAccount(new SavingsAccount("SB1001", "Deepika S J", "2209", 45000.00, "SMS + App Push"));
            createAccount(new CurrentAccount("CA2001", "Bengaluru Tech Solutions", "4321", 120000.00, "Email + SMS"));
            createAccount(new SavingsAccount("SB1002", "Aarav Sharma", "1111", 8500.00, "App Push"));
        }

        public synchronized void createAccount(Account acc) {
            if (accounts.containsKey(acc.getAccountNo())) {
                throw new IllegalArgumentException("Account number already exists.");
            }
            accounts.put(acc.getAccountNo(), acc);
            pushNotification(acc.getAccountNo(), acc.getContactChannel(), "INFO",
                String.format("Welcome %s! %s Account %s opened with Rs. %.2f.",
                    acc.getHolderName(), acc.getAccountType(), acc.getAccountNo(), acc.getBalance()));
        }

        public String authenticate(String accountNo, String pin) {
            Account acc = accounts.get(accountNo.toUpperCase());
            if (acc == null || !acc.verifyPin(pin)) {
                return null;
            }
            String token = UUID.randomUUID().toString();
            activeSessions.put(token, acc.getAccountNo());
            return token;
        }

        public Account getAccountBySession(String token) {
            if (token == null) return null;
            String accNo = activeSessions.get(token);
            return accNo != null ? accounts.get(accNo) : null;
        }

        public void logout(String token) {
            if (token != null) activeSessions.remove(token);
        }

        // Returns ONLY transactions belonging to the authenticated account
        public List<Transaction> getMyTransactions(String accountNo) {
            List<Transaction> mine = transactions.stream()
                    .filter(t -> t.getAccountNo().equals(accountNo))
                    .collect(Collectors.toList());
            Collections.reverse(mine);
            return mine;
        }

        // Returns ONLY notifications belonging to the authenticated account
        public List<Notification> getMyNotifications(String accountNo) {
            List<Notification> mine = notifications.stream()
                    .filter(n -> n.getAccountNo().equals(accountNo))
                    .collect(Collectors.toList());
            Collections.reverse(mine);
            return mine;
        }

        public synchronized String executeTransaction(Account source, String action, String toAccNo, double amount, String note) {
            if ("DEPOSIT".equalsIgnoreCase(action)) {
                source.deposit(amount);
                String txnId = "TXN" + txnCounter.getAndIncrement();
                transactions.add(new Transaction(txnId, source.getAccountNo(), "DEPOSIT", amount, source.getBalance(), note));
                pushNotification(source.getAccountNo(), source.getContactChannel(), "SUCCESS",
                    String.format("Credited Rs. %.2f to %s (%s). Avl Bal: Rs. %.2f.", amount, source.getAccountNo(), txnId, source.getBalance()));
                return "Deposit successful (" + txnId + ")";

            } else if ("WITHDRAW".equalsIgnoreCase(action)) {
                try {
                    source.withdraw(amount);
                } catch (IllegalArgumentException ex) {
                    pushNotification(source.getAccountNo(), source.getContactChannel(), "ALERT",
                        String.format("Declined debit of Rs. %.2f on %s: %s", amount, source.getAccountNo(), ex.getMessage()));
                    throw ex;
                }
                String txnId = "TXN" + txnCounter.getAndIncrement();
                transactions.add(new Transaction(txnId, source.getAccountNo(), "WITHDRAW", amount, source.getBalance(), note));
                String severity = source.getBalance() < 2000 ? "ALERT" : "INFO";
                pushNotification(source.getAccountNo(), source.getContactChannel(), severity,
                    String.format("Debited Rs. %.2f from %s (%s). Avl Bal: Rs. %.2f.", amount, source.getAccountNo(), txnId, source.getBalance()));
                return "Withdrawal successful (" + txnId + ")";

            } else if ("TRANSFER".equalsIgnoreCase(action)) {
                Account target = accounts.get(toAccNo.toUpperCase());
                if (target == null) throw new IllegalArgumentException("Beneficiary account not found: " + toAccNo);
                if (source.getAccountNo().equals(target.getAccountNo())) {
                    throw new IllegalArgumentException("Cannot transfer to your own account.");
                }
                try {
                    source.withdraw(amount);
                } catch (IllegalArgumentException ex) {
                    pushNotification(source.getAccountNo(), source.getContactChannel(), "ALERT",
                        String.format("Transfer of Rs. %.2f to %s failed: %s", amount, target.getAccountNo(), ex.getMessage()));
                    throw ex;
                }
                target.deposit(amount);
                String txnId = "TXN" + txnCounter.getAndIncrement();

                // Each user's ledger and alerts remain strictly private to their own account
                transactions.add(new Transaction(txnId, source.getAccountNo(), "TRANSFER_OUT", amount, source.getBalance(), "To " + target.getAccountNo() + ": " + note));
                transactions.add(new Transaction(txnId, target.getAccountNo(), "TRANSFER_IN", amount, target.getBalance(), "From " + source.getAccountNo() + ": " + note));

                pushNotification(source.getAccountNo(), source.getContactChannel(), "INFO",
                    String.format("Sent Rs. %.2f to %s (%s). Avl Bal: Rs. %.2f.", amount, target.getAccountNo(), txnId, source.getBalance()));
                pushNotification(target.getAccountNo(), target.getContactChannel(), "SUCCESS",
                    String.format("Received Rs. %.2f from %s (%s). Avl Bal: Rs. %.2f.", amount, source.getAccountNo(), txnId, target.getBalance()));
                return "Transfer completed (" + txnId + ")";
            }
            throw new IllegalArgumentException("Unsupported transaction action.");
        }

        private void pushNotification(String accountNo, String channel, String severity, String message) {
            notifications.add(new Notification("NTF" + notifCounter.getAndIncrement(), accountNo, channel, severity, message));
        }
    }

    private static final BankService bankService = new BankService();

    // 6. Embedded HTTP Server with Session Cookie Security
    public static void main(String[] args) throws IOException {
        int port = 8082;
        HttpServer server = HttpServer.create(new InetSocketAddress(port), 0);

        server.createContext("/", exchange -> {
            if ("GET".equals(exchange.getRequestMethod())) {
                sendResponse(exchange, 200, "text/html; charset=UTF-8", getHtmlPage());
            } else {
                sendResponse(exchange, 405, "text/plain", "Method Not Allowed");
            }
        });

        // Login Endpoint
        server.createContext("/api/login", exchange -> {
            if ("POST".equals(exchange.getRequestMethod())) {
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                String accNo = extractJsonField(body, "accountNo");
                String pin = extractJsonField(body, "pin");
                String token = bankService.authenticate(accNo, pin);
                if (token != null) {
                    exchange.getResponseHeaders().add("Set-Cookie", "BANK_SESSION=" + token + "; HttpOnly; Path=/; SameSite=Strict");
                    sendResponse(exchange, 200, "application/json", "{\"authenticated\":true}");
                } else {
                    sendResponse(exchange, 401, "application/json", "{\"error\":\"Invalid Account Number or PIN\"}");
                }
            }
        });

        // Logout Endpoint
        server.createContext("/api/logout", exchange -> {
            if ("POST".equals(exchange.getRequestMethod())) {
                bankService.logout(getSessionToken(exchange));
                exchange.getResponseHeaders().add("Set-Cookie", "BANK_SESSION=; HttpOnly; Path=/; Max-Age=0");
                sendResponse(exchange, 200, "application/json", "{\"loggedOut\":true}");
            }
        });

        // Register New Private Account Endpoint
        server.createContext("/api/register", exchange -> {
            if ("POST".equals(exchange.getRequestMethod())) {
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                try {
                    String accNo = extractJsonField(body, "accountNo");
                    String holder = extractJsonField(body, "holderName");
                    String pin = extractJsonField(body, "pin");
                    String type = extractJsonField(body, "type");
                    String channel = extractJsonField(body, "channel");
                    double balance = Double.parseDouble(extractJsonField(body, "balance"));

                    if (accNo.isBlank() || holder.isBlank() || pin.length() < 4) {
                        throw new IllegalArgumentException("Account No, Name, and 4-digit PIN are required.");
                    }
                    Account acc = "Current".equalsIgnoreCase(type)
                            ? new CurrentAccount(accNo, holder, pin, balance, channel)
                            : new SavingsAccount(accNo, holder, pin, balance, channel);
                    bankService.createAccount(acc);

                    String token = bankService.authenticate(accNo, pin);
                    exchange.getResponseHeaders().add("Set-Cookie", "BANK_SESSION=" + token + "; HttpOnly; Path=/; SameSite=Strict");
                    sendResponse(exchange, 201, "application/json", "{\"created\":true}");
                } catch (Exception e) {
                    sendResponse(exchange, 400, "application/json", "{\"error\":\"" + escape(e.getMessage()) + "\"}");
                }
            }
        });

        // Private User Data Endpoint (Only returns authenticated user's records)
        server.createContext("/api/me", exchange -> {
            if ("GET".equals(exchange.getRequestMethod())) {
                Account me = bankService.getAccountBySession(getSessionToken(exchange));
                if (me == null) {
                    sendResponse(exchange, 401, "application/json", "{\"error\":\"Unauthorized\"}");
                    return;
                }
                String txns = bankService.getMyTransactions(me.getAccountNo()).stream()
                        .map(Transaction::toJson)
                        .collect(Collectors.joining(",", "[", "]"));
                String notifs = bankService.getMyNotifications(me.getAccountNo()).stream()
                        .map(Notification::toJson)
                        .collect(Collectors.joining(",", "[", "]"));
                String payload = String.format("{\"account\":%s,\"transactions\":%s,\"notifications\":%s}", me.toJson(), txns, notifs);
                sendResponse(exchange, 200, "application/json", payload);
            }
        });

        // Execute Transaction for Authenticated User Only
        server.createContext("/api/transaction", exchange -> {
            if ("POST".equals(exchange.getRequestMethod())) {
                Account me = bankService.getAccountBySession(getSessionToken(exchange));
                if (me == null) {
                    sendResponse(exchange, 401, "application/json", "{\"error\":\"Session expired. Please log in again.\"}");
                    return;
                }
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                try {
                    String action = extractJsonField(body, "action");
                    String toAcc = extractJsonField(body, "toAccount");
                    String note = extractJsonField(body, "note");
                    double amount = Double.parseDouble(extractJsonField(body, "amount"));
                    String msg = bankService.executeTransaction(me, action, toAcc, amount, note);
                    sendResponse(exchange, 200, "application/json", "{\"message\":\"" + escape(msg) + "\"}");
                } catch (Exception e) {
                    sendResponse(exchange, 400, "application/json", "{\"error\":\"" + escape(e.getMessage()) + "\"}");
                }
            }
        });

        server.setExecutor(null);
        server.start();
        System.out.println("Secure Online Banking Server running at http://localhost:" + port);
    }

    private static String getSessionToken(HttpExchange exchange) {
        List<String> cookies = exchange.getRequestHeaders().get("Cookie");
        if (cookies == null) return null;
        for (String header : cookies) {
            for (String part : header.split(";")) {
                String trimmed = part.trim();
                if (trimmed.startsWith("BANK_SESSION=")) {
                    return trimmed.substring("BANK_SESSION=".length());
                }
            }
        }
        return null;
    }

    private static void sendResponse(HttpExchange exchange, int status, String contentType, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static String extractJsonField(String json, String key) {
        Pattern pattern = Pattern.compile("\"" + key + "\"\\s*:\\s*\"?([^\",}]+)\"?");
        Matcher matcher = pattern.matcher(json);
        return matcher.find() ? matcher.group(1).trim() : "";
    }

    private static String escape(String s) {
        return s == null ? "" : s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    // 7. Web Frontend (Private Login Gate + Personal Banking Dashboard)
    private static String getHtmlPage() {
        return """
        <!DOCTYPE html>
        <html lang="en">
        <head>
            <meta charset="UTF-8">
            <meta name="viewport" content="width=device-width, initial-scale=1.0">
            <title>Secure Online Banking (Private Portal)</title>
            <style>
                body { font-family: 'Segoe UI', sans-serif; background: #f1f5f9; margin: 0; padding: 24px; color: #0f172a; }
                .container { max-width: 1120px; margin: auto; }
                .auth-box { max-width: 440px; margin: 40px auto; background: #fff; padding: 28px; border-radius: 12px; box-shadow: 0 6px 20px rgba(0,0,0,0.08); }
                .topbar { display: flex; justify-content: space-between; align-items: center; margin-bottom: 18px; }
                h2 { margin: 0; color: #1e3a8a; }
                .grid-2 { display: grid; grid-template-columns: 1fr 1fr; gap: 18px; margin-bottom: 18px; }
                @media (max-width: 850px) { .grid-2 { grid-template-columns: 1fr; } }
                .card { background: #fff; padding: 20px; border-radius: 10px; box-shadow: 0 3px 10px rgba(0,0,0,0.06); margin-bottom: 18px; }
                .card h3 { margin-top: 0; font-size: 16px; color: #334155; border-bottom: 1px solid #e2e8f0; padding-bottom: 8px; }
                .profile-banner { background: linear-gradient(135deg, #1e3a8a, #2563eb); color: #fff; padding: 22px; border-radius: 12px; margin-bottom: 18px; display: flex; justify-content: space-between; align-items: center; flex-wrap: wrap; gap: 14px; }
                .profile-banner .bal { font-size: 28px; font-weight: 700; }
                .stack { display: flex; flex-direction: column; gap: 12px; }
                .form-row { display: grid; grid-template-columns: repeat(auto-fit, minmax(140px, 1fr)); gap: 10px; margin-bottom: 10px; }
                input, select { padding: 10px; border: 1px solid #cbd5e1; border-radius: 6px; font-size: 14px; }
                button { padding: 10px 14px; border: none; border-radius: 6px; cursor: pointer; font-weight: 600; background: #1d4ed8; color: #fff; }
                button:hover { background: #1e40af; }
                .btn-logout { background: #dc2626; }
                .btn-logout:hover { background: #b91c1c; }
                .link-btn { background: none; color: #1d4ed8; text-decoration: underline; padding: 0; margin-top: 10px; font-size: 13px; }
                table { width: 100%; border-collapse: collapse; font-size: 13.5px; }
                th, td { text-align: left; padding: 10px 8px; border-bottom: 1px solid #e2e8f0; }
                th { background: #f8fafc; color: #475569; }
                .notif-list { max-height: 310px; overflow-y: auto; display: flex; flex-direction: column; gap: 8px; }
                .notif-item { padding: 10px 12px; border-radius: 6px; font-size: 13px; border-left: 4px solid #3b82f6; background: #eff6ff; }
                .notif-item.SUCCESS { border-left-color: #16a34a; background: #f0fdf4; }
                .notif-item.ALERT { border-left-color: #dc2626; background: #fef2f2; }
                .notif-meta { font-size: 11px; color: #64748b; margin-bottom: 3px; font-weight: 600; }
                .status-banner { padding: 10px 14px; border-radius: 6px; margin-bottom: 14px; display: none; font-size: 13.5px; font-weight: 600; }
            </style>
        </head>
        <body>
            <div class="container">
                <div id="banner" class="status-banner"></div>

                <!-- AUTHENTICATION VIEW -->
                <div id="authView" class="auth-box">
                    <h2 style="margin-bottom: 6px;">Secure NetBanking Login</h2>
                    <p style="font-size: 13px; color: #64748b; margin-top: 0;">Only authenticated account holders can view their balance, ledger, and alerts.</p>

                    <form id="loginForm" class="stack">
                        <input type="text" id="loginAccNo" placeholder="Account Number (e.g., SB1001)" required>
                        <input type="password" id="loginPin" placeholder="4-Digit Security PIN" required>
                        <button type="submit">Access My Account</button>
                    </form>

                    <form id="registerForm" class="stack" style="display:none;">
                        <input type="text" id="regAccNo" placeholder="Choose Account No (e.g., SB1003)" required>
                        <input type="text" id="regName" placeholder="Your Full Name" required>
                        <input type="password" id="regPin" minlength="4" placeholder="Create 4-Digit Security PIN" required>
                        <select id="regType">
                            <option value="Savings">Savings Account</option>
                            <option value="Current">Current Account</option>
                        </select>
                        <input type="number" id="regBalance" step="0.01" min="0" placeholder="Initial Deposit (Rs.)" required>
                        <select id="regChannel">
                            <option value="SMS + App Push">SMS + App Push</option>
                            <option value="Email + SMS">Email + SMS</option>
                            <option value="App Push">App Push Only</option>
                        </select>
                        <button type="submit">Open Private Account</button>
                    </form>

                    <button type="button" class="link-btn" id="toggleAuthBtn" onclick="toggleAuthMode()">New customer? Open a private account</button>
                </div>

                <!-- PRIVATE DASHBOARD VIEW -->
                <div id="dashboardView" style="display:none;">
                    <div class="topbar">
                        <h2>My Private Banking Portal</h2>
                        <button class="btn-logout" onclick="logout()">Logout</button>
                    </div>

                    <div class="profile-banner">
                        <div>
                            <div style="font-size: 13px; opacity: 0.85;" id="myMeta">Account • Type</div>
                            <div style="font-size: 22px; font-weight: 700; margin: 4px 0;" id="myName">Holder Name</div>
                            <div style="font-size: 12.5px; opacity: 0.9;" id="myRule">Policy • Alert Channel</div>
                        </div>
                        <div style="text-align: right;">
                            <div style="font-size: 12px; opacity: 0.85;">AVAILABLE BALANCE</div>
                            <div class="bal" id="myBalance">Rs. 0.00</div>
                        </div>
                    </div>

                    <div class="card">
                        <h3>Initiate Personal Transaction</h3>
                        <form id="txnForm">
                            <div class="form-row">
                                <select id="action" onchange="toggleBeneficiary()">
                                    <option value="DEPOSIT">Deposit to My Account</option>
                                    <option value="WITHDRAW">Withdraw from My Account</option>
                                    <option value="TRANSFER">Transfer to Another Account</option>
                                </select>
                                <input type="text" id="toAccount" placeholder="Beneficiary Account No (e.g., SB1002)" style="display:none;">
                                <input type="number" id="amount" step="0.01" min="1" placeholder="Amount (Rs.)" required>
                                <input type="text" id="note" placeholder="Remarks (e.g., Fees, UPI)" required>
                                <button type="submit">Submit</button>
                            </div>
                        </form>
                    </div>

                    <div class="grid-2">
                        <div class="card">
                            <h3>My Private Transaction History</h3>
                            <table>
                                <thead>
                                    <tr>
                                        <th>Txn ID</th>
                                        <th>Type</th>
                                        <th>Amount</th>
                                        <th>Balance</th>
                                        <th>Remarks</th>
                                    </tr>
                                </thead>
                                <tbody id="txnsBody"></tbody>
                            </table>
                        </div>

                        <div class="card">
                            <h3>My Private Security & Transaction Alerts</h3>
                            <div id="notifList" class="notif-list"></div>
                        </div>
                    </div>
                </div>
            </div>

            <script>
                let isRegister = false;

                function showBanner(msg, isError) {
                    const b = document.getElementById('banner');
                    b.style.display = 'block';
                    b.style.background = isError ? '#fee2e2' : '#dcfce7';
                    b.style.color = isError ? '#991b1b' : '#166534';
                    b.innerText = msg;
                }

                function toggleAuthMode() {
                    isRegister = !isRegister;
                    document.getElementById('loginForm').style.display = isRegister ? 'none' : 'flex';
                    document.getElementById('registerForm').style.display = isRegister ? 'flex' : 'none';
                    document.getElementById('toggleAuthBtn').innerText = isRegister
                        ? 'Already have an account? Login here'
                        : 'New customer? Open a private account';
                }

                function toggleBeneficiary() {
                    const isTransfer = document.getElementById('action').value === 'TRANSFER';
                    document.getElementById('toAccount').style.display = isTransfer ? 'block' : 'none';
                }

                async function loadMyDashboard() {
                    const res = await fetch('/api/me');
                    if (!res.ok) {
                        document.getElementById('authView').style.display = 'block';
                        document.getElementById('dashboardView').style.display = 'none';
                        return;
                    }
                    const data = await res.json();
                    const acc = data.account;

                    document.getElementById('authView').style.display = 'none';
                    document.getElementById('dashboardView').style.display = 'block';

                    document.getElementById('myMeta').innerText = `${acc.accountNo} • ${acc.type} Account`;
                    document.getElementById('myName').innerText = acc.holderName;
                    document.getElementById('myRule').innerText = `${acc.rule} • Alerts: ${acc.channel}`;
                    document.getElementById('myBalance').innerText = 'Rs. ' + acc.balance.toLocaleString('en-IN', {minimumFractionDigits: 2});

                    document.getElementById('txnsBody').innerHTML = data.transactions.map(t => `
                        <tr>
                            <td><strong>${t.txnId}</strong></td>
                            <td>${t.type}</td>
                            <td>Rs. ${t.amount.toFixed(2)}</td>
                            <td>Rs. ${t.postBalance.toFixed(2)}</td>
                            <td>${t.note}</td>
                        </tr>
                    `).join('');

                    document.getElementById('notifList').innerHTML = data.notifications.map(n => `
                        <div class="notif-item ${n.severity}">
                            <div class="notif-meta">[${n.channel}] • ${n.timestamp}</div>
                            <div>${n.message}</div>
                        </div>
                    `).join('');
                }

                document.getElementById('loginForm').addEventListener('submit', async (e) => {
                    e.preventDefault();
                    const res = await fetch('/api/login', {
                        method: 'POST',
                        headers: { 'Content-Type': 'application/json' },
                        body: JSON.stringify({
                            accountNo: document.getElementById('loginAccNo').value.trim(),
                            pin: document.getElementById('loginPin').value.trim()
                        })
                    });
                    const data = await res.json();
                    if (res.ok) {
                        document.getElementById('banner').style.display = 'none';
                        e.target.reset();
                        loadMyDashboard();
                    } else {
                        showBanner(data.error, true);
                    }
                });

                document.getElementById('registerForm').addEventListener('submit', async (e) => {
                    e.preventDefault();
                    const res = await fetch('/api/register', {
                        method: 'POST',
                        headers: { 'Content-Type': 'application/json' },
                        body: JSON.stringify({
                            accountNo: document.getElementById('regAccNo').value.trim(),
                            holderName: document.getElementById('regName').value.trim(),
                            pin: document.getElementById('regPin').value.trim(),
                            type: document.getElementById('regType').value,
                            balance: parseFloat(document.getElementById('regBalance').value),
                            channel: document.getElementById('regChannel').value
                        })
                    });
                    const data = await res.json();
                    if (res.ok) {
                        showBanner('Private account created and logged in!', false);
                        e.target.reset();
                        loadMyDashboard();
                    } else {
                        showBanner(data.error, true);
                    }
                });

                document.getElementById('txnForm').addEventListener('submit', async (e) => {
                    e.preventDefault();
                    const res = await fetch('/api/transaction', {
                        method: 'POST',
                        headers: { 'Content-Type': 'application/json' },
                        body: JSON.stringify({
                            action: document.getElementById('action').value,
                            toAccount: document.getElementById('toAccount').value.trim(),
                            amount: parseFloat(document.getElementById('amount').value),
                            note: document.getElementById('note').value.trim()
                        })
                    });
                    const data = await res.json();
                    if (res.ok) {
                        showBanner(data.message, false);
                        e.target.reset();
                        toggleBeneficiary();
                    } else {
                        showBanner(data.error, true);
                    }
                    loadMyDashboard();
                });

                async function logout() {
                    await fetch('/api/logout', { method: 'POST' });
                    document.getElementById('banner').style.display = 'none';
                    loadMyDashboard();
                }

                loadMyDashboard();
            </script>
        </body>
        </html>
        """;
    }
}