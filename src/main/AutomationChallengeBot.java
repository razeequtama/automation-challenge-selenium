package main;

import java.io.InputStream;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Scanner;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

import org.openqa.selenium.By;
import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebElement;
import org.openqa.selenium.chrome.ChromeDriver;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

public class AutomationChallengeBot {

    private static final boolean USE_FAST_JS_FILL = true;

    private static final String CHALLENGE_URL = "https://www.theautomationchallenge.com/";
    private static final Path EXCEL_PATH = Paths.get("challenge.xlsx");

    private static final Map<String, String> LABEL_TO_EXCEL_HEADER = new LinkedHashMap<String, String>();
    private static final Map<String, String> LABEL_TO_ID_PREFIX = new LinkedHashMap<String, String>();

    static {
        LABEL_TO_EXCEL_HEADER.put("Company Name", "company_name");
        LABEL_TO_EXCEL_HEADER.put("Address", "company_address");
        LABEL_TO_EXCEL_HEADER.put("EIN", "employer_identification_number");
        LABEL_TO_EXCEL_HEADER.put("Sector", "sector");
        LABEL_TO_EXCEL_HEADER.put("Automation Tool", "automation_tool");
        LABEL_TO_EXCEL_HEADER.put("Annual Saving", "annual_automation_saving");
        LABEL_TO_EXCEL_HEADER.put("Date", "date_of_first_project");

        LABEL_TO_ID_PREFIX.put("Company Name", "company_name_input_field");
        LABEL_TO_ID_PREFIX.put("Address", "address_input_field");
        LABEL_TO_ID_PREFIX.put("EIN", "ein_input_field");
        LABEL_TO_ID_PREFIX.put("Sector", "sector_input_field");
        LABEL_TO_ID_PREFIX.put("Automation Tool", "automation_tool_input_field");
        LABEL_TO_ID_PREFIX.put("Annual Saving", "annual_saving_input_field");
        LABEL_TO_ID_PREFIX.put("Date", "date_input_field");
    }

    private static final String JS_FILL_AND_SUBMIT =
        "const values = arguments[0];"
        + "const idPrefixes = arguments[1];"
        + "function isVisible(el) {"
        + "  if (!el || el.offsetParent === null) return false;"
        + "  const rect = el.getBoundingClientRect();"
        + "  if (rect.width === 0 || rect.height === 0) return false;"
        + "  let cur = el;"
        + "  while (cur && cur.nodeType === 1) {"
        + "    const st = window.getComputedStyle(cur);"
        + "    if (st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity) === 0) return false;"
        + "    cur = cur.parentElement;"
        + "  }"
        + "  return true;"
        + "}"
        + "const targets = {};"
        + "const labels = document.querySelectorAll('div.content');"
        + "for (let i = 0; i < labels.length; i++) {"
        + "  const lbl = labels[i];"
        + "  if (!isVisible(lbl)) continue;"
        + "  const name = lbl.textContent.trim();"
        + "  if (!Object.prototype.hasOwnProperty.call(values, name) || targets[name]) continue;"
        + "  let anc = lbl.parentElement;"
        + "  for (let depth = 0; depth < 6 && anc; depth++) {"
        + "    const visibleInputs = Array.prototype.filter.call(anc.querySelectorAll('input'), isVisible);"
        + "    if (visibleInputs.length === 1) { targets[name] = visibleInputs[0]; break; }"
        + "    if (visibleInputs.length > 1) break;"
        + "    anc = anc.parentElement;"
        + "  }"
        + "}"
        + "const keys = Object.keys(values);"
        + "for (let i = 0; i < keys.length; i++) {"
        + "  const k = keys[i];"
        + "  if (targets[k]) continue;"
        + "  const prefix = idPrefixes[k];"
        + "  if (!prefix) continue;"
        + "  const candidates = document.querySelectorAll('input[id^=\"' + prefix + '\"]');"
        + "  for (let j = 0; j < candidates.length; j++) {"
        + "    if (isVisible(candidates[j])) { targets[k] = candidates[j]; break; }"
        + "  }"
        + "}"
        + "for (let i = 0; i < keys.length; i++) {"
        + "  if (!targets[keys[i]]) return false;"
        + "}"
        + "const setter = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'value').set;"
        + "for (let i = 0; i < keys.length; i++) {"
        + "  const k = keys[i];"
        + "  const input = targets[k];"
        + "  setter.call(input, values[k]);"
        + "  input.dispatchEvent(new Event('input', { bubbles: true }));"
        + "  input.dispatchEvent(new Event('change', { bubbles: true }));"
        + "  input.dispatchEvent(new Event('blur', { bubbles: true }));"
        + "}"
        + "const buttons = document.querySelectorAll('button');"
        + "for (let i = 0; i < buttons.length; i++) {"
        + "  if (buttons[i].textContent.trim() === 'Submit' && isVisible(buttons[i])) {"
        + "    buttons[i].click();"
        + "    return true;"
        + "  }"
        + "}"
        + "return false;";

    private static final String JS_GET_ROUND_TEXT =
        "const buttons = document.querySelectorAll('button');"
        + "for (let i = 0; i < buttons.length; i++) {"
        + "  const txt = buttons[i].textContent.trim();"
        + "  if (txt.indexOf('Round ') === 0 && buttons[i].offsetParent !== null) {"
        + "    const st = window.getComputedStyle(buttons[i]);"
        + "    if (st.display !== 'none' && st.visibility !== 'hidden') return txt;"
        + "  }"
        + "}"
        + "return '';";

    private static final String JS_IS_POPUP_VISIBLE =
        "const grey = document.querySelector('.greyout');"
        + "if (grey) {"
        + "  const gst = window.getComputedStyle(grey);"
        + "  if (gst.display !== 'none' && gst.visibility !== 'hidden' && parseFloat(gst.opacity) > 0) return true;"
        + "}"
        + "const frames = document.querySelectorAll('iframe[src*=\"recaptcha\"]');"
        + "for (let i = 0; i < frames.length; i++) {"
        + "  const r = frames[i].getBoundingClientRect();"
        + "  const fst = window.getComputedStyle(frames[i]);"
        + "  if (r.width > 100 && r.height > 40 && fst.display !== 'none' && fst.visibility !== 'hidden') return true;"
        + "}"
        + "return false;";

    public static void main(String[] args) throws Exception {
    	List<Map<String, String>> rows = loadChallengeRows(EXCEL_PATH);
        System.out.println("Loaded " + rows.size() + " rows from " + EXCEL_PATH.toAbsolutePath());

        WebDriver driver = new ChromeDriver();
        driver.manage().timeouts().implicitlyWait(Duration.ZERO);
        driver.manage().window().maximize();
        driver.get(CHALLENGE_URL);

        Scanner scanner = new Scanner(System.in);
        scanner.nextLine();
        scanner.close();

        JavascriptExecutor js = (JavascriptExecutor) driver;
        long startNanos = System.nanoTime();

        clickVisibleButtonByText(driver, "Start");
        String firstRound = waitForRoundStart(js, 15000);
        System.out.println("Started! Active indicator: " + firstRound);

        for (int i = 0; i < rows.size(); i++) {
            Map<String, String> rowData = rows.get(i);
            String beforeRound = getRoundText(js);
            
            waitIfPopupVisible(js);

            boolean submitted = false;
            long fillDeadline = System.currentTimeMillis() + 10000;
            while (!submitted && System.currentTimeMillis() < fillDeadline) {
                if (isPopupVisible(js)) {
                    waitIfPopupVisible(js);
                }
                if (USE_FAST_JS_FILL) {
                    Object res = js.executeScript(JS_FILL_AND_SUBMIT, rowData, LABEL_TO_ID_PREFIX);
                    submitted = Boolean.TRUE.equals(res);
                } else {
                    submitted = fillAndSubmitWithSelenium(driver, rowData);
                }
                if (!submitted) {
                    Thread.sleep(10);
                }
            }

            if (!submitted) {
                throw new IllegalStateException("Could not fill/submit row " + (i + 1)
                        + " (" + rowData.get("Company Name") + ").");
            }

            if (i < rows.size() - 1) {
                waitForNextRound(js, beforeRound, i + 1);
            }
        }

        double elapsedSec = (System.nanoTime() - startNanos) / 1_000_000_000.0;
        System.out.printf("Done submitting %d rows! Local elapsed: %.2f s%n", rows.size(), elapsedSec);
    }

    private static boolean fillAndSubmitWithSelenium(WebDriver driver, Map<String, String> rowData) {
        Map<String, WebElement> found = new LinkedHashMap<String, WebElement>();
        for (String label : rowData.keySet()) {
            WebElement input = findVisibleInputForLabel(driver, label);
            if (input == null) {
                return false;
            }
            found.put(label, input);
        }
        for (Map.Entry<String, String> entry : rowData.entrySet()) {
            WebElement input = found.get(entry.getKey());
            input.clear();
            input.sendKeys(entry.getValue());
        }
        return clickVisibleButtonByText(driver, "Submit");
    }

    private static WebElement findVisibleInputForLabel(WebDriver driver, String label) {
        String xpath = "//div[@class='content' and normalize-space(.)='" + label
                + "']/ancestor::div[contains(@class,'bubble-element') "
                + "and contains(@class,'Group')][1]//input";

        for (WebElement el : driver.findElements(By.xpath(xpath))) {
            try {
                if (el.isDisplayed() && el.isEnabled()) {
                    return el;
                }
            } catch (org.openqa.selenium.StaleElementReferenceException e) {

            }
        }

        String prefix = LABEL_TO_ID_PREFIX.get(label);

        if (prefix == null) {
            return null;
        }

        for (WebElement el : driver.findElements(
                By.xpath("//input[starts-with(@id,'" + prefix + "')]"))) {
            try {
                if (el.isDisplayed() && el.isEnabled()) {
                    return el;
                }
            } catch (org.openqa.selenium.StaleElementReferenceException e) {

            }
        }

        return null;
    }

    private static boolean clickVisibleButtonByText(WebDriver driver, String text) {
        for (WebElement btn : driver.findElements(By.xpath("//button[normalize-space(.)='" + text + "']"))) {
            if (btn.isDisplayed()) {
                btn.click();
                return true;
            }
        }
        return false;
    }

    private static String getRoundText(JavascriptExecutor js) {
        Object res = js.executeScript(JS_GET_ROUND_TEXT);
        return res == null ? "" : res.toString();
    }

    private static boolean isPopupVisible(JavascriptExecutor js) {
        return Boolean.TRUE.equals(js.executeScript(JS_IS_POPUP_VISIBLE));
    }

    private static void waitIfPopupVisible(JavascriptExecutor js) throws InterruptedException {
        if (!isPopupVisible(js)) {
            return;
        }
        System.out.println(">>> Popup/reCAPTCHA detected! Solve it in Chrome; bot will resume automatically...");
        long deadline = System.currentTimeMillis() + 180000;
        while (isPopupVisible(js) && System.currentTimeMillis() < deadline) {
            Thread.sleep(200);
        }
    }

    private static String waitForRoundStart(JavascriptExecutor js, long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            String rt = getRoundText(js);
            if (!rt.isEmpty()) {
                return rt;
            }
            Thread.sleep(15);
        }
        return "";
    }

    private static void waitForNextRound(JavascriptExecutor js, String previousRound, int submittedRow)
            throws InterruptedException {
        long start = System.currentTimeMillis();
        long hardDeadline = start + 180000;
        boolean warned = false;

        while (System.currentTimeMillis() < hardDeadline) {
            String current = getRoundText(js);
            if (!current.isEmpty() && !current.equals(previousRound) && !isPopupVisible(js)) {
                return;
            }
            if (!warned && (isPopupVisible(js) || (System.currentTimeMillis() - start) > 3000)) {
                System.out.println(">>> Paused after row " + submittedRow
                        + " (check Chrome for a reCAPTCHA/popup). Waiting to resume...");
                warned = true;
            }
            Thread.sleep(warned ? 200 : 10);
        }
        throw new IllegalStateException("Timed out waiting for round after row " + submittedRow);
    }

    private static List<Map<String, String>> loadChallengeRows(Path xlsxPath) throws Exception {
        List<String[]> rawRows = new ArrayList<String[]>();

        try (ZipFile zip = new ZipFile(xlsxPath.toFile())) {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            
            factory.setNamespaceAware(false);
            factory.setFeature(
                    "http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature(
                    "http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature(
                    "http://xml.org/sax/features/external-parameter-entities", false);
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            
            factory.setNamespaceAware(false);
            DocumentBuilder builder = factory.newDocumentBuilder();

            // Read shared strings table
            List<String> sharedStrings = new ArrayList<String>();
            ZipEntry ssEntry = zip.getEntry("xl/sharedStrings.xml");
            if (ssEntry != null) {
                try (InputStream ssStream = zip.getInputStream(ssEntry)) {
                    Document ssDoc = builder.parse(ssStream);
                    NodeList siNodes = ssDoc.getElementsByTagName("si");
                    for (int i = 0; i < siNodes.getLength(); i++) {
                        Element si = (Element) siNodes.item(i);
                        NodeList tNodes = si.getElementsByTagName("t");
                        StringBuilder sb = new StringBuilder();
                        for (int j = 0; j < tNodes.getLength(); j++) {
                            sb.append(tNodes.item(j).getTextContent());
                        }
                        sharedStrings.add(sb.toString());
                    }
                }
            }


            ZipEntry sheetEntry = zip.getEntry("xl/worksheets/sheet1.xml");
            if (sheetEntry == null) {
                throw new IllegalStateException("xl/worksheets/sheet1.xml not found in " + xlsxPath);
            }
            try (InputStream shStream = zip.getInputStream(sheetEntry)) {
                Document shDoc = builder.parse(shStream);
                NodeList rowNodes = shDoc.getElementsByTagName("row");
                for (int r = 0; r < rowNodes.getLength(); r++) {
                    Element rowEl = (Element) rowNodes.item(r);
                    NodeList cNodes = rowEl.getElementsByTagName("c");
                    Map<Integer, String> colMap = new HashMap<Integer, String>();
                    int maxCol = -1;
                    for (int c = 0; c < cNodes.getLength(); c++) {
                        Element cell = (Element) cNodes.item(c);
                        int colIdx = colRefToIndex(cell.getAttribute("r"));
                        String type = cell.getAttribute("t");
                        String value = "";
                        if ("s".equals(type)) {
                            NodeList v = cell.getElementsByTagName("v");
                            if (v.getLength() > 0) {
                                value = sharedStrings.get(Integer.parseInt(v.item(0).getTextContent().trim()));
                            }
                        } else if ("inlineStr".equals(type)) {
                            NodeList t = cell.getElementsByTagName("t");
                            if (t.getLength() > 0) {
                                value = t.item(0).getTextContent();
                            }
                        } else {
                            NodeList v = cell.getElementsByTagName("v");
                            if (v.getLength() > 0) {
                                value = v.item(0).getTextContent();
                            }
                        }
                        colMap.put(colIdx, value);
                        if (colIdx > maxCol) {
                            maxCol = colIdx;
                        }
                    }
                    String[] rowArr = new String[maxCol + 1];
                    for (int col = 0; col <= maxCol; col++) {
                        rowArr[col] = colMap.containsKey(col) ? colMap.get(col) : "";
                    }
                    rawRows.add(rowArr);
                }
            }
        }

        if (rawRows.size() < 2) {
            throw new IllegalStateException("Excel sheet has no data rows.");
        }

        String[] header = rawRows.get(0);
        Map<String, Integer> headerIndex = new HashMap<String, Integer>();
        for (int c = 0; c < header.length; c++) {
            headerIndex.put(header[c].trim(), c);
        }

        List<Map<String, String>> result = new ArrayList<>();
        for (int r = 1; r < rawRows.size(); r++) {
            String[] rowArr = rawRows.get(r);
            Map<String, String> mapped = new LinkedHashMap<String, String>();
            for (Map.Entry<String, String> entry : LABEL_TO_EXCEL_HEADER.entrySet()) {
                Integer idx = headerIndex.get(entry.getValue());
                if (idx == null) {
                    throw new IllegalStateException("Missing column in Excel: " + entry.getValue());
                }
                mapped.put(entry.getKey(), idx < rowArr.length ? rowArr[idx] : "");
            }
            result.add(mapped);
        }
        return result;
    }

    private static int colRefToIndex(String cellRef) {
        int col = 0;
        for (int i = 0; i < cellRef.length(); i++) {
            char ch = cellRef.charAt(i);
            if (ch >= 'A' && ch <= 'Z') {
                col = col * 26 + (ch - 'A' + 1);
            } else if (ch >= 'a' && ch <= 'z') {
                col = col * 26 + (ch - 'a' + 1);
            } else {
                break;
            }
        }
        return col - 1;
    }
}