package main;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.awt.image.WritableRaster;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.imageio.ImageIO;

import org.openqa.selenium.Alert;
import org.openqa.selenium.By;
import org.openqa.selenium.Cookie;
import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.NoAlertPresentException;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebElement;
import org.openqa.selenium.chrome.ChromeDriver;
import org.openqa.selenium.support.ui.WebDriverWait;

public class AutomationChallengeOCRBot {

    private static final String CHALLENGE_URL = "https://rpachallengeocr.azurewebsites.net/";
    private static final Path WORK_DIR = Paths.get("ocr_temp");
    private static final Path OUTPUT_CSV = Paths.get("result.csv");


    private static final String TESSERACT_OVERRIDE = null;

    private static final DateTimeFormatter DATE_DMY = DateTimeFormatter.ofPattern("dd-MM-yyyy");

    private static final Map<String, Integer> MONTHS = new HashMap<String, Integer>();
    static {
        MONTHS.put("jan", 1);  MONTHS.put("feb", 2);  MONTHS.put("mar", 3);
        MONTHS.put("apr", 4);  MONTHS.put("may", 5);  MONTHS.put("jun", 6);
        MONTHS.put("jul", 7);  MONTHS.put("aug", 8);  MONTHS.put("sep", 9);
        MONTHS.put("oct", 10); MONTHS.put("nov", 11); MONTHS.put("dec", 12);
    }

    private static final Pattern P_INV_PRIMARY = Pattern.compile("(?i)Invoice\\s*#\\s*([0-9]{3,12})");
    private static final Pattern P_INV_FALLBACK = Pattern.compile("#\\s*([0-9]{3,12})");
    private static final Pattern P_ISO_DATE = Pattern.compile("\\b(20\\d{2})[ \\t]*-[ \\t]*(\\d{2})[ \\t]*-[ \\t]*(\\d{2})\\b");
    private static final Pattern P_MDY_DATE = Pattern.compile(
            "(?i)\\b(Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)[a-z]*\\.?[ \\t]+(\\d{1,2})[ \\t]*[,.]?[ \\t]*(20\\d{2})\\b");
    private static final Pattern P_DMY_TEXT_DATE = Pattern.compile(
            "(?i)\\b(\\d{1,2})[ \\t]+(Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)[a-z]*\\.?[ \\t]*[,.]?[ \\t]*(20\\d{2})\\b");

    private static final String CURRENCY_OPT = "(?:[\\$€£]|(?<=\\s)S(?=\\d))?";
    private static final Pattern P_BALANCE_DUE = Pattern.compile(
            "(?i)Balance[ \\t]*Due[:\\t ]*" + CURRENCY_OPT + "[ \\t]*([0-9][0-9.,]*\\.\\d{2})");
    private static final Pattern P_SUBTOTAL = Pattern.compile(
            "(?i)Sub[ \\t]*total[:\\t ]*" + CURRENCY_OPT + "[ \\t]*([0-9][0-9.,]*\\.\\d{2})");
    private static final Pattern P_TAX = Pattern.compile(
            "(?i)(?:Sales[ \\t]*)?Tax[^:\\r\\n0-9]*(?:\\([^)]*\\))?[:\\t ]*" + CURRENCY_OPT + "[ \\t]*([0-9][0-9.,]*\\.\\d{2})");
    private static final Pattern P_TOTAL_LINE = Pattern.compile(
            "(?i)\\btotal\\b[:\\t ]*" + CURRENCY_OPT + "[ \\t]*([0-9][0-9.,]*\\.\\d{2})\\b");

    private static final Pattern P_STREET_LINE = Pattern.compile("^\\d{1,5}[ \\t]+[A-Za-z]");
    private static final Pattern P_COMPANY_SUFFIX = Pattern.compile(
            "(?i)\\b(Corp\\.?|Corporation|Inc\\.?|LLC|Ltd\\.?|LLP|Co\\.?|Group|Enterprises)\\b");
    private static final Pattern P_STOP_BEFORE_RECIPIENT = Pattern.compile(
            "(?i)^(bill[ \\t]*to|att:|dear[ \\t]+(?:ms|mr|mrs|sir)|item\\b|#\\s+item)");
    private static final Pattern P_SKIP_HEADER_LINE = Pattern.compile(
            "(?i)^(invoice\\b|#?\\s*\\d+|date:?\\b|balance[ \\t]*due|po[ \\t]+\\d+)");
    private static final Pattern P_LEADING_INVOICE = Pattern.compile("(?i)^INVOICE[ \\t]+");
    private static final Pattern P_TRAILING_BLEED = Pattern.compile(
            "(?i)[ \\t]+(?:INVOICE\\b|Date:?[ \\t]|Balance[ \\t]*Due|PO[ \\t]+\\d|20\\d{2}-\\d{2}-\\d{2}|#[ \\t]*\\d).*$");
    private static final Pattern P_PHONE = Pattern.compile("^\\(?\\d{3}\\)?[ \\t-]\\d{3}[ \\t-]\\d{4}");

    private static class TableRow {
        final String id;
        final String dueDateText;
        final LocalDate dueDate;
        final String invoiceUrl;

        TableRow(String id, String dueDateText, LocalDate dueDate, String invoiceUrl) {
            this.id = id;
            this.dueDateText = dueDateText;
            this.dueDate = dueDate;
            this.invoiceUrl = invoiceUrl;
        }
    }

    private static class ParsedInvoice {
        String invoiceNo = "";
        String invoiceDate = "";
        String companyName = "";
        String totalDue = "";
        Boolean mathCheck = null;
        String rawText = "";

        int validFieldCount() {
            int c = 0;
            if (invoiceNo.matches("\\d{3,12}")) c++;
            if (invoiceDate.matches("\\d{2}-\\d{2}-\\d{4}")) c++;
            if (!companyName.isEmpty()) c++;
            if (totalDue.matches("\\d+\\.\\d{2}")) c++;
            return c;
        }

        boolean isCompleteAndValid() {
            return validFieldCount() == 4 && !Boolean.FALSE.equals(mathCheck);
        }

        boolean isBetterThan(ParsedInvoice other) {
            if (other == null) return true;
            if (this.isCompleteAndValid() && !other.isCompleteAndValid()) return true;
            if (!this.isCompleteAndValid() && other.isCompleteAndValid()) return false;
            if (this.validFieldCount() != other.validFieldCount()) {
                return this.validFieldCount() > other.validFieldCount();
            }
            return Boolean.TRUE.equals(this.mathCheck) && !Boolean.TRUE.equals(other.mathCheck);
        }
    }

    private static class FinalRow {
        final TableRow table;
        final ParsedInvoice invoice;

        FinalRow(TableRow table, ParsedInvoice invoice) {
            this.table = table;
            this.invoice = invoice;
        }
    }

    public static void main(String[] args) throws Exception {

        String tesseractExe = findTesseractExecutable();
        System.out.println("Using Tesseract: " + tesseractExe);
        prepareCleanWorkDir(WORK_DIR);

        LocalDate today = LocalDate.now();
        System.out.println("Today (system clock): " + today.format(DATE_DMY));

        WebDriver driver = new ChromeDriver();
        driver.manage().timeouts().implicitlyWait(Duration.ZERO);
        driver.manage().window().maximize();
        driver.get(CHALLENGE_URL);

        WebDriverWait wait = new WebDriverWait(driver, Duration.ofSeconds(15));
        wait.until(d -> !d.findElements(By.id("start")).isEmpty());

        long startNanos = System.nanoTime();


        clickStartAndWait(driver, wait);


        List<TableRow> allRows = readAllTableRows(driver, wait);
        System.out.println("Total table rows read: " + allRows.size());


        List<TableRow> dueRows = new ArrayList<TableRow>();
        for (TableRow row : allRows) {
            if (!row.dueDate.isAfter(today)) {
                dueRows.add(row);
            }
        }
        System.out.println("Due on/before " + today.format(DATE_DMY) + ": " + dueRows.size()
                + " (skipped " + (allRows.size() - dueRows.size()) + " future rows)");
        if (dueRows.isEmpty()) {
            throw new IllegalStateException("No invoices matched Due Date <= " + today.format(DATE_DMY));
        }


        final String cookieHeader = buildCookieHeader(driver);


        int threads = Math.min(dueRows.size(), Math.max(2, Runtime.getRuntime().availableProcessors()));
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        List<Future<FinalRow>> futures = new ArrayList<Future<FinalRow>>();
        try {
            for (int i = 0; i < dueRows.size(); i++) {
                final int idx = i;
                final TableRow row = dueRows.get(i);
                futures.add(pool.submit(new Callable<FinalRow>() {
                    @Override
                    public FinalRow call() throws Exception {
                        Path rawImg = downloadInvoice(row.invoiceUrl, cookieHeader, WORK_DIR, idx);
                        ParsedInvoice parsed = ocrAndParseInvoice(tesseractExe, rawImg, WORK_DIR, idx);
                        return new FinalRow(row, parsed);
                    }
                }));
            }

            List<FinalRow> results = new ArrayList<FinalRow>();
            boolean anyIncomplete = false;
            for (int i = 0; i < futures.size(); i++) {
                FinalRow fr = futures.get(i).get();
                results.add(fr);
                ParsedInvoice inv = fr.invoice;
                System.out.printf("Row %2d | %s | %s | No=%s | Date=%s | Co=%s | Total=%s | math=%s%n",
                        i + 1, fr.table.id, fr.table.dueDateText,
                        inv.invoiceNo, inv.invoiceDate, inv.companyName, inv.totalDue,
                        inv.mathCheck == null ? "n/a" : inv.mathCheck);
                if (inv.validFieldCount() < 4) {
                    anyIncomplete = true;
                    System.out.println("   >>> INCOMPLETE OCR TEXT FOR " + fr.table.invoiceUrl + ":\n" + inv.rawText);
                }
            }


            writeCsv(OUTPUT_CSV, results);
            System.out.println("Wrote CSV: " + OUTPUT_CSV.toAbsolutePath());

            if (anyIncomplete) {
                throw new IllegalStateException(
                        "One or more invoices had missing OCR fields (see console output). Aborting upload so you don't lose the attempt.");
            }

            WebElement fileInput = driver.findElement(By.cssSelector("input[type='file'][name='csv']"));
            fileInput.sendKeys(OUTPUT_CSV.toAbsolutePath().toString());

            String outcome = waitForUploadOutcome(driver);
            double elapsedSec = (System.nanoTime() - startNanos) / 1_000_000_000.0;
            System.out.printf("Upload outcome: %s | Local elapsed: %.2f s%n", outcome, elapsedSec);
            System.out.println("Chrome left open so you can take your screenshot.");
        } finally {
            pool.shutdownNow();
        }
    }

    private static void clickStartAndWait(WebDriver driver, WebDriverWait wait) throws InterruptedException {
        WebElement startBtn = driver.findElement(By.id("start"));
        if (startBtn.isEnabled() && !startBtn.getText().trim().equalsIgnoreCase("In Progress")) {
            startBtn.click();
            wait.until(d -> {
                List<WebElement> btns = d.findElements(By.id("start"));
                if (btns.isEmpty()) return false;
                WebElement b = btns.get(0);
                return !b.isEnabled() || b.getText().trim().equalsIgnoreCase("In Progress");
            });

            Thread.sleep(300);
        }
        wait.until(d -> !d.findElements(By.cssSelector("#tableSandbox tbody tr td a")).isEmpty());
    }

    @SuppressWarnings("unchecked")
    private static List<TableRow> readAllTableRows(WebDriver driver, WebDriverWait wait) throws InterruptedException {
        JavascriptExecutor js = (JavascriptExecutor) driver;
        List<TableRow> rows = new ArrayList<TableRow>();
        Set<String> seenIds = new LinkedHashSet<String>();


        js.executeScript(
            "const btns = document.querySelectorAll('#tableSandbox_paginate a.paginate_button');"
            + "for (let i = 0; i < btns.length; i++) {"
            + "  if (btns[i].textContent.trim() === '1' && !btns[i].classList.contains('current')) {"
            + "    btns[i].click(); break;"
            + "  }"
            + "}");

        while (true) {

            List<List<String>> pageData = (List<List<String>>) js.executeScript(
                "const out = [];"
                + "const trs = document.querySelectorAll('#tableSandbox tbody tr');"
                + "for (let i = 0; i < trs.length; i++) {"
                + "  const tds = trs[i].querySelectorAll('td');"
                + "  if (tds.length < 4) continue;"
                + "  const a = tds[3].querySelector('a');"
                + "  if (!a) continue;"
                + "  out.push([tds[1].textContent.trim(), tds[2].textContent.trim(), a.href]);"
                + "}"
                + "return out;");

            String firstRowId = "";
            for (List<String> r : pageData) {
                String id = r.get(0);
                String dueText = r.get(1);
                String href = r.get(2);
                if (id.isEmpty()) continue;

                if (firstRowId.isEmpty()) {
                    firstRowId = id;
                }
                if (seenIds.add(id)) {
                    LocalDate dueDate = LocalDate.parse(dueText, DATE_DMY);
                    rows.add(new TableRow(id, dueText, dueDate, href));
                }
            }

            // Check if Next button is disabled (last page)
            Boolean hasNext = (Boolean) js.executeScript(
                "const next = document.getElementById('tableSandbox_next');"
                + "if (!next || next.classList.contains('disabled')) return false;"
                + "next.click();"
                + "return true;");

            if (!Boolean.TRUE.equals(hasNext)) {
                break;
            }

            final String prevFirstId = firstRowId;
            wait.until(d -> {
                Object nowFirst = js.executeScript(
                    "const td = document.querySelector('#tableSandbox tbody tr td:nth-child(2)');"
                    + "return td ? td.textContent.trim() : '';");
                String s = nowFirst == null ? "" : nowFirst.toString();
                return !s.isEmpty() && !s.equals(prevFirstId);
            });
        }
        return rows;
    }

    private static void safeClick(WebDriver driver, WebElement el) {
        try {
            el.click();
        } catch (Exception ex) {
            ((JavascriptExecutor) driver).executeScript("arguments[0].click();", el);
        }
    }

    private static String buildCookieHeader(WebDriver driver) {
        StringBuilder sb = new StringBuilder();
        for (Cookie c : driver.manage().getCookies()) {
            if (sb.length() > 0) sb.append("; ");
            sb.append(c.getName()).append("=").append(c.getValue());
        }
        return sb.toString();
    }

    private static Path downloadInvoice(String fileUrl, String cookieHeader, Path workDir, int idx) throws IOException {
        String lower = fileUrl.toLowerCase(Locale.ROOT);
        String ext = lower.endsWith(".png") ? ".png" : ".jpg";
        Path out = workDir.resolve("inv_" + idx + ext);

        HttpURLConnection conn = (HttpURLConnection) new URL(fileUrl).openConnection();
        conn.setInstanceFollowRedirects(true);
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(15000);
        conn.setRequestProperty("User-Agent", "Mozilla/5.0");
        if (!cookieHeader.isEmpty()) {
            conn.setRequestProperty("Cookie", cookieHeader);
        }

        int code = conn.getResponseCode();
        if (code != HttpURLConnection.HTTP_OK) {
            throw new IOException("HTTP " + code + " downloading " + fileUrl);
        }
        try (InputStream in = conn.getInputStream()) {
            Files.copy(in, out, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } finally {
            conn.disconnect();
        }
        return out;
    }

    private static ParsedInvoice ocrAndParseInvoice(String tesseractExe, Path rawImg, Path workDir, int idx)
            throws IOException, InterruptedException {
        Path prep2x = workDir.resolve("inv_" + idx + "_2x.png");
        preprocessForOcr(rawImg, prep2x, 2.0);

        ParsedInvoice best = runAndParse(tesseractExe, prep2x, "3");
        if (best.isCompleteAndValid()) return best;

        ParsedInvoice p6 = runAndParse(tesseractExe, prep2x, "6");
        if (p6.isBetterThan(best)) best = p6;
        if (best.isCompleteAndValid()) return best;

        ParsedInvoice p4 = runAndParse(tesseractExe, rawImg, "4");
        if (p4.isBetterThan(best)) best = p4;
        if (best.isCompleteAndValid()) return best;

        Path prep3x = workDir.resolve("inv_" + idx + "_3x.png");
        preprocessForOcr(rawImg, prep3x, 3.0);
        ParsedInvoice p11 = runAndParse(tesseractExe, prep3x, "11");
        if (p11.isBetterThan(best)) best = p11;

        return best;
    }

    private static ParsedInvoice runAndParse(String tesseractExe, Path imagePath, String psm)
            throws IOException, InterruptedException {
        String text = runTesseract(tesseractExe, imagePath, psm);
        ParsedInvoice parsed = parseInvoice(text);
        parsed.rawText = text;
        return parsed;
    }

    private static void preprocessForOcr(Path input, Path outputPng, double scale) throws IOException {
        BufferedImage src = ImageIO.read(input.toFile());
        if (src == null) {
            throw new IOException("Could not decode image: " + input);
        }
        int newW = (int) Math.round(src.getWidth() * scale);
        int newH = (int) Math.round(src.getHeight() * scale);

        BufferedImage gray = new BufferedImage(newW, newH, BufferedImage.TYPE_BYTE_GRAY);
        Graphics2D g = gray.createGraphics();
        try {
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, newW, newH);
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.drawImage(src, 0, 0, newW, newH, null);
        } finally {
            g.dispose();
        }


        WritableRaster raster = gray.getRaster();
        byte[] pixels = ((DataBufferByte) raster.getDataBuffer()).getData();
        for (int i = 0; i < pixels.length; i++) {
            int v = pixels[i] & 0xFF;
            if (v <= 110) {
                pixels[i] = 0;
            } else if (v >= 215) {
                pixels[i] = (byte) 255;
            } else {
                pixels[i] = (byte) Math.round((v - 110) * 255.0 / 105.0);
            }
        }
        ImageIO.write(gray, "png", outputPng.toFile());
    }

    private static String runTesseract(String tesseractExe, Path imagePath, String psm)
            throws IOException, InterruptedException {
        ProcessBuilder pb = new ProcessBuilder(
                tesseractExe,
                imagePath.toAbsolutePath().toString(),
                "stdout",
                "-l", "eng",
                "--oem", "1",
                "--psm", psm,
                "-c", "tessedit_do_invert=0");

        pb.environment().put("OMP_THREAD_LIMIT", "1");

        Process proc = pb.start();

        Thread errDrainer = new Thread(new Runnable() {
            @Override
            public void run() {
                try (InputStream err = proc.getErrorStream()) {
                    byte[] buf = new byte[1024];
                    while (err.read(buf) != -1) { /* discard warnings */ }
                } catch (IOException ignored) { }
            }
        });
        errDrainer.setDaemon(true);
        errDrainer.start();

        ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
        try (InputStream in = proc.getInputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) != -1) {
                outBytes.write(buf, 0, n);
            }
        }
        int exit = proc.waitFor();
        errDrainer.join(2000);
        if (exit != 0) {
            throw new IOException("Tesseract exited with code " + exit + " on " + imagePath);
        }
        return new String(outBytes.toByteArray(), StandardCharsets.UTF_8);
    }

    private static ParsedInvoice parseInvoice(String text) {
        ParsedInvoice res = new ParsedInvoice();
        List<String> lines = new ArrayList<String>();
        for (String rawLine : text.split("\\r?\\n")) {
            String cleaned = rawLine.replaceAll("\\s+", " ").trim();
            if (!cleaned.isEmpty()) {
                lines.add(cleaned);
            }
        }

        Matcher m = P_INV_PRIMARY.matcher(text);
        if (!m.find()) {
            m = P_INV_FALLBACK.matcher(text);
            if (m.find()) {
                res.invoiceNo = m.group(1);
            }
        } else {
            res.invoiceNo = m.group(1);
        }

  
        res.invoiceDate = extractInvoiceDate(text);

        String balanceDue = matchAmount(P_BALANCE_DUE, text);
        String subtotal = matchAmount(P_SUBTOTAL, text);
        String tax = matchAmount(P_TAX, text);

        String total = "";
        for (String ln : lines) {
            String low = ln.toLowerCase(Locale.ROOT);
            if (low.contains("subtotal")) continue;
            if (low.matches(".*total\\s*\\([€$£]\\).*")) continue;
            Matcher tm = P_TOTAL_LINE.matcher(ln);
            while (tm.find()) {
                String candidate = cleanAmount(tm.group(1));
                if (!candidate.isEmpty()) {
                    total = candidate;
                }
            }
        }

        res.totalDue = !total.isEmpty() ? total : balanceDue;
        if (!subtotal.isEmpty() && !tax.isEmpty() && !res.totalDue.isEmpty()) {
            try {
                double expected = Double.parseDouble(subtotal) + Double.parseDouble(tax);
                if (!balanceDue.isEmpty() && Math.abs(Double.parseDouble(balanceDue) - expected) < 0.02) {
                    res.totalDue = balanceDue;
                    res.mathCheck = Boolean.TRUE;
                } else if (!total.isEmpty() && Math.abs(Double.parseDouble(total) - expected) < 0.02) {
                    res.totalDue = total;
                    res.mathCheck = Boolean.TRUE;
                } else {
                    res.mathCheck = Boolean.FALSE;
                }
            } catch (NumberFormatException ignored) {
                res.mathCheck = null;
            }
        } else if (!balanceDue.isEmpty() && !total.isEmpty() && !balanceDue.equals(total)) {
            res.mathCheck = Boolean.FALSE;
        }

        List<String> headerLines = new ArrayList<String>();
        for (String ln : lines) {
            if (P_STOP_BEFORE_RECIPIENT.matcher(ln).find()) break;
            String cleaned = cleanCompanyLine(ln);
            if (cleaned.isEmpty()) continue;
            if (P_SKIP_HEADER_LINE.matcher(cleaned).find()) continue;
            if (P_PHONE.matcher(cleaned).find() || cleaned.contains("@")) continue;
            headerLines.add(cleaned);
        }

        for (int i = 0; i < headerLines.size() - 1; i++) {
            String cand = headerLines.get(i);
            String nxt = headerLines.get(i + 1);
            if (P_STREET_LINE.matcher(nxt).find() && !Character.isDigit(cand.charAt(0))) {
                if (!cand.toLowerCase(Locale.ROOT).startsWith("acme")) {
                    res.companyName = cand;
                    break;
                }
            }
        }

        if (res.companyName.isEmpty()) {
            for (String cand : headerLines) {
                if (P_COMPANY_SUFFIX.matcher(cand).find() && !cand.toLowerCase(Locale.ROOT).startsWith("acme")) {
                    res.companyName = cand;
                    break;
                }
            }
        }
        return res;
    }

    private static String extractInvoiceDate(String text) {

        Matcher mIso = P_ISO_DATE.matcher(text);
        if (mIso.find()) {
            String out = safeFormatDate(mIso.group(1), mIso.group(2), mIso.group(3));
            if (!out.isEmpty()) return out;
        }

        Matcher mMdy = P_MDY_DATE.matcher(text);
        if (mMdy.find()) {
            Integer mon = MONTHS.get(mMdy.group(1).substring(0, 3).toLowerCase(Locale.ROOT));
            if (mon != null) {
                String out = safeFormatDate(mMdy.group(3), String.valueOf(mon), mMdy.group(2));
                if (!out.isEmpty()) return out;
            }
        }

        Matcher mDmy = P_DMY_TEXT_DATE.matcher(text);
        if (mDmy.find()) {
            Integer mon = MONTHS.get(mDmy.group(2).substring(0, 3).toLowerCase(Locale.ROOT));
            if (mon != null) {
                String out = safeFormatDate(mDmy.group(3), String.valueOf(mon), mDmy.group(1));
                if (!out.isEmpty()) return out;
            }
        }
        return "";
    }

    private static String safeFormatDate(String yearStr, String monthStr, String dayStr) {
        try {
            int y = Integer.parseInt(yearStr);
            int m = Integer.parseInt(monthStr);
            int d = Integer.parseInt(dayStr);
            return LocalDate.of(y, m, d).format(DATE_DMY);
        } catch (NumberFormatException | DateTimeException ex) {
            return "";
        }
    }

    private static String matchAmount(Pattern p, String text) {
        Matcher m = p.matcher(text);
        return m.find() ? cleanAmount(m.group(1)) : "";
    }

    private static String cleanAmount(String raw) {
        String s = raw.replaceAll("[^0-9.,]", "").replace(",", "");
        if (s.isEmpty()) return "";
        int firstDot = s.indexOf('.');
        int lastDot = s.lastIndexOf('.');
        if (firstDot != lastDot) {

            s = s.substring(0, lastDot).replace(".", "") + s.substring(lastDot);
        }
        if (s.matches("\\d+\\.\\d{2}")) {
            String[] parts = s.split("\\.");
            String intPart = parts[0].replaceFirst("^0+(?=\\d)", "");
            return intPart + "." + parts[1];
        }
        return "";
    }

    private static String cleanCompanyLine(String line) {
        String s = P_LEADING_INVOICE.matcher(line).replaceFirst("");
        s = P_TRAILING_BLEED.split(s)[0].trim();
        s = s.replaceFirst("^[^A-Za-z0-9]+", "").trim();
        return s;
    }

    private static void writeCsv(Path outputCsv, List<FinalRow> results) throws IOException {
        try (BufferedWriter w = Files.newBufferedWriter(outputCsv, StandardCharsets.UTF_8)) {
            w.write("ID,DueDate,InvoiceNo,InvoiceDate,CompanyName,TotalDue\r\n");
            for (FinalRow fr : results) {
                String line = csvField(fr.table.id) + ","
                        + csvField(fr.table.dueDateText) + ","
                        + csvField(fr.invoice.invoiceNo) + ","
                        + csvField(fr.invoice.invoiceDate) + ","
                        + csvField(fr.invoice.companyName) + ","
                        + csvField(fr.invoice.totalDue) + "\r\n";
                w.write(line);
            }
        }
    }

    private static String csvField(String value) {
        if (value == null) return "";
        if (value.contains(",") || value.contains("\"") || value.contains("\n") || value.contains("\r")) {
            return "\"" + value.replace("\"", "\"\"") + "\"";
        }
        return value;
    }

    private static String waitForUploadOutcome(WebDriver driver) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 20000;
        while (System.currentTimeMillis() < deadline) {
            try {
                Alert alert = driver.switchTo().alert();
                return "Alert: " + alert.getText();
            } catch (NoAlertPresentException ignored) { }

            List<WebElement> success = driver.findElements(By.cssSelector(".success-container"));
            if (!success.isEmpty() && success.get(0).isDisplayed()) {
                String scoreText = "";
                List<WebElement> scoreEl = driver.findElements(By.cssSelector(".success-score"));
                if (!scoreEl.isEmpty()) {
                    scoreText = scoreEl.get(0).getText().trim();
                }
                return "CONGRATS! " + scoreText;
            }
            Thread.sleep(150);
        }
        return "Finished waiting — check Chrome window.";
    }

    private static String findTesseractExecutable() {
        List<String> candidates = new ArrayList<String>();
        if (TESSERACT_OVERRIDE != null && !TESSERACT_OVERRIDE.trim().isEmpty()) {
            candidates.add(TESSERACT_OVERRIDE.trim());
        }
        candidates.add("tesseract");
        candidates.add("C:\\Program Files\\Tesseract-OCR\\tesseract.exe");
        candidates.add("C:\\Program Files (x86)\\Tesseract-OCR\\tesseract.exe");
        String localAppData = System.getenv("LOCALAPPDATA");
        if (localAppData != null && !localAppData.isEmpty()) {
            candidates.add(localAppData + "\\Programs\\Tesseract-OCR\\tesseract.exe");
            candidates.add(localAppData + "\\Tesseract-OCR\\tesseract.exe");
        }
        for (String cand : candidates) {
            if (!"tesseract".equals(cand) && !new File(cand).isFile()) {
                continue;
            }
            if (canRunTesseract(cand)) {
                return cand;
            }
        }
        throw new IllegalStateException(
                "Tesseract OCR not found. Install Tesseract for Windows (with English 'eng' data), "
                + "or set TESSERACT_OVERRIDE to your tesseract.exe path.");
    }

    private static boolean canRunTesseract(String exe) {
        try {
            Process p = new ProcessBuilder(exe, "--version").redirectErrorStream(true).start();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                while (br.readLine() != null) { /* drain */ }
            }
            return p.waitFor() == 0;
        } catch (Exception ex) {
            return false;
        }
    }

    private static void prepareCleanWorkDir(Path dir) throws IOException {
        Files.createDirectories(dir);
        try (java.util.stream.Stream<Path> stream = Files.list(dir)) {
            for (Path p : Arrays.asList(stream.toArray(Path[]::new))) {
                if (Files.isRegularFile(p)) {
                    Files.deleteIfExists(p);
                }
            }
        }
    }
}