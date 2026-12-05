package com.school.service;

import com.lowagie.text.*;
import com.lowagie.text.pdf.*;
import com.school.model.Models.School;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * Builds official-looking, print-ready A4 documents in memory. Nothing is written to disk.
 * Layout: page border, school header (logo + name + address + contact), title banner,
 * bordered tables, signature lines at the bottom, small footer.
 */
@Service
public class PdfService {
    private static final Logger log = LoggerFactory.getLogger(PdfService.class);
    private static final Color NAVY = new Color(23, 37, 84);
    private static final Color HEAD = new Color(226, 232, 240);
    private static final Color LABEL = new Color(241, 245, 249);
    private static final Color LINE = new Color(100, 116, 139);
    private static final Color GOLD = new Color(180, 130, 20);

    /** A block of a document: optional heading, then a table or a paragraph. */
    public record Section(String heading, List<List<String>> rows, boolean header, String text, boolean boldLast) {
        /** Table whose first row is the column header. */
        public static Section table(String heading, List<List<String>> rows) { return new Section(heading, rows, true, null, false); }
        /** Like table, but the last row (a total) is shown bold and shaded. */
        public static Section totalled(String heading, List<List<String>> rows) { return new Section(heading, rows, true, null, true); }
        /** Label / value pairs: even columns are labels. */
        public static Section pairs(String heading, List<List<String>> rows) { return new Section(heading, rows, false, null, false); }
        public static Section text(String text) { return new Section(null, null, false, text, false); }
    }

    public byte[] build(School s, String title, List<Section> sections, List<String> signatures) {
        return build(s, title, null, sections, signatures);
    }

    /** subtitle is an optional line under the title, for example "Session 2026-2027" or "Month: 2026-11". */
    public byte[] build(School s, String title, String subtitle, List<Section> sections, List<String> signatures) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Document doc = new Document(PageSize.A4, 40, 40, 36, 52);
        try {
            PdfWriter w = PdfWriter.getInstance(doc, out);
            w.setPageEvent(new Frame(s));
            doc.open();
            header(doc, s);
            banner(doc, title, subtitle);
            for (Section sec : sections) section(doc, sec);
            signatures(doc, signatures);
            doc.close();
        } catch (DocumentException e) {
            throw new IllegalStateException("Could not build PDF", e);
        }
        return out.toByteArray();
    }

    // ---- pieces ----

    private void header(Document doc, School s) throws DocumentException {
        PdfPTable t = new PdfPTable(new float[]{1.1f, 5f, 1.1f});
        t.setWidthPercentage(100);
        PdfPCell logoCell = plain();
        if (s.logoUrl != null && s.logoUrl.startsWith("https://res.cloudinary.com/")) {
            try {
                Image logo = Image.getInstance(URI.create(s.logoUrl).toURL());
                logo.scaleToFit(62, 62);
                logoCell.addElement(logo);
            } catch (Exception e) {
                log.warn("Could not load logo for school {}", s.id, e);
            }
        }
        t.addCell(logoCell);
        PdfPCell mid = plain();
        mid.setHorizontalAlignment(Element.ALIGN_CENTER);
        mid.addElement(centered(s.name == null ? "" : s.name.toUpperCase(), new Font(Font.HELVETICA, 19, Font.BOLD, NAVY), 2));
        if (s.address != null) mid.addElement(centered(s.address, new Font(Font.HELVETICA, 9), 1));
        mid.addElement(centered(joinNonBlank("  |  ", s.registrationNo == null ? null : "Reg. No: " + s.registrationNo,
                s.phone == null ? null : "Ph: " + s.phone, s.email, s.website), new Font(Font.HELVETICA, 8.5f, Font.NORMAL, LINE), 0));
        t.addCell(mid);
        t.addCell(plain());
        doc.add(t);
        // double rule under the header
        PdfPTable rule = new PdfPTable(1);
        rule.setWidthPercentage(100);
        rule.setSpacingBefore(4);
        PdfPCell r = new PdfPCell(new Phrase(" ", new Font(Font.HELVETICA, 2)));
        r.setBorder(Rectangle.BOTTOM);
        r.setBorderWidthBottom(2.2f);
        r.setBorderColorBottom(NAVY);
        r.setPadding(0);
        rule.addCell(r);
        doc.add(rule);
    }

    private void banner(Document doc, String title, String subtitle) throws DocumentException {
        PdfPTable t = new PdfPTable(1);
        t.setWidthPercentage(60);
        t.setHorizontalAlignment(Element.ALIGN_CENTER);
        t.setSpacingBefore(12);
        t.setSpacingAfter(subtitle == null ? 14 : 4);
        PdfPCell c = new PdfPCell(new Phrase(title.toUpperCase(), new Font(Font.HELVETICA, 13, Font.BOLD, Color.WHITE)));
        c.setBackgroundColor(NAVY);
        c.setHorizontalAlignment(Element.ALIGN_CENTER);
        c.setPadding(6);
        c.setBorderColor(NAVY);
        t.addCell(c);
        doc.add(t);
        if (subtitle != null) {
            Paragraph p = centered(subtitle, new Font(Font.HELVETICA, 10, Font.BOLD, LINE), 0);
            p.setSpacingAfter(12);
            doc.add(p);
        }
    }

    private void section(Document doc, Section sec) throws DocumentException {
        if (sec.heading() != null) {
            Paragraph h = new Paragraph(sec.heading().toUpperCase(), new Font(Font.HELVETICA, 10, Font.BOLD, NAVY));
            h.setSpacingBefore(4);
            h.setSpacingAfter(3);
            doc.add(h);
        }
        if (sec.text() != null) {
            Paragraph p = new Paragraph(sec.text(), new Font(Font.HELVETICA, 11));
            p.setLeading(18);
            p.setAlignment(Element.ALIGN_JUSTIFIED);
            p.setSpacingBefore(6);
            p.setSpacingAfter(12);
            doc.add(p);
        }
        if (sec.rows() == null || sec.rows().isEmpty()) return;
        int cols = sec.rows().get(0).size();
        PdfPTable t = new PdfPTable(cols);
        t.setWidthPercentage(100);
        t.setSpacingAfter(10);
        t.setHeaderRows(sec.header() ? 1 : 0);
        t.setSplitLate(false);
        if (cols == 2) t.setWidths(sec.header() ? new float[]{3f, 1f} : new float[]{1.3f, 2f});
        int last = sec.rows().size() - 1;
        for (int r = 0; r <= last; r++) {
            boolean head = sec.header() && r == 0;
            boolean total = sec.boldLast() && r == last;
            for (int c = 0; c < cols; c++) {
                boolean label = !sec.header() && c % 2 == 0;
                boolean right = sec.header() && !head && c > 0 && looksNumeric(sec.rows().get(r).get(c));
                Font f = new Font(Font.HELVETICA, 9.5f, head || label || total ? Font.BOLD : Font.NORMAL, head ? NAVY : Color.BLACK);
                PdfPCell cell = new PdfPCell(new Phrase(v(sec.rows().get(r).get(c)), f));
                cell.setPadding(5);
                cell.setBorderColor(LINE);
                cell.setBorderWidth(0.6f);
                if (head) { cell.setBackgroundColor(HEAD); cell.setHorizontalAlignment(Element.ALIGN_CENTER); }
                else if (label || total) cell.setBackgroundColor(LABEL);
                if (right) cell.setHorizontalAlignment(Element.ALIGN_RIGHT);
                t.addCell(cell);
            }
        }
        doc.add(t);
    }

    private void signatures(Document doc, List<String> labels) throws DocumentException {
        Paragraph date = new Paragraph("Date: " + LocalDate.now().format(DateTimeFormatter.ofPattern("dd MMM yyyy")),
                new Font(Font.HELVETICA, 9.5f));
        date.setSpacingBefore(26);
        doc.add(date);
        int n = labels.size();
        float[] widths = new float[n * 2 - 1];
        for (int i = 0; i < widths.length; i++) widths[i] = i % 2 == 0 ? 3f : 1f;
        PdfPTable t = new PdfPTable(widths);
        t.setWidthPercentage(100);
        t.setSpacingBefore(46);
        t.setKeepTogether(true);
        for (int i = 0; i < n; i++) {
            PdfPCell c = new PdfPCell(new Phrase(labels.get(i), new Font(Font.HELVETICA, 9.5f, Font.BOLD)));
            c.setBorder(Rectangle.TOP);
            c.setBorderColorTop(LINE);
            c.setBorderWidthTop(0.8f);
            c.setHorizontalAlignment(Element.ALIGN_CENTER);
            c.setPaddingTop(4);
            t.addCell(c);
            if (i < n - 1) t.addCell(plain());
        }
        doc.add(t);
    }

    /** Page border, watermark-free footer and page numbers. */
    private static class Frame extends PdfPageEventHelper {
        private final School school;
        Frame(School school) { this.school = school; }
        @Override public void onEndPage(PdfWriter w, Document d) {
            PdfContentByte cb = w.getDirectContentUnder();
            cb.setColorStroke(NAVY);
            cb.setLineWidth(1.6f);
            cb.rectangle(20, 20, d.getPageSize().getWidth() - 40, d.getPageSize().getHeight() - 40);
            cb.stroke();
            cb.setColorStroke(GOLD);
            cb.setLineWidth(0.5f);
            cb.rectangle(24, 24, d.getPageSize().getWidth() - 48, d.getPageSize().getHeight() - 48);
            cb.stroke();
            Font f = new Font(Font.HELVETICA, 7.5f, Font.ITALIC, LINE);
            ColumnText.showTextAligned(w.getDirectContent(), Element.ALIGN_CENTER,
                    new Phrase("This is a computer generated document" + (school.name == null ? "" : " of " + school.name)
                            + "  |  Page " + w.getPageNumber(), f),
                    d.getPageSize().getWidth() / 2, 32, 0);
        }
    }

    // ---- helpers ----

    private static PdfPCell plain() {
        PdfPCell c = new PdfPCell();
        c.setBorder(Rectangle.NO_BORDER);
        return c;
    }

    private static Paragraph centered(String s, Font f, float after) {
        Paragraph p = new Paragraph(s, f);
        p.setAlignment(Element.ALIGN_CENTER);
        p.setSpacingAfter(after);
        return p;
    }

    private static String joinNonBlank(String sep, String... parts) {
        StringBuilder b = new StringBuilder();
        for (String p : parts) if (p != null && !p.isBlank()) b.append(b.length() > 0 ? sep : "").append(p);
        return b.toString();
    }

    private static boolean looksNumeric(String s) { return s != null && s.matches("-?[\\d,]+(\\.\\d+)?"); }

    private static String v(String s) { return s == null || s.isBlank() ? "-" : s; }

    /** Amount in Indian words, for salary slips and receipts. 1250 -> "Rupees One Thousand Two Hundred Fifty Only". */
    public static String rupeesInWords(java.math.BigDecimal amount) {
        long n = amount == null ? 0 : amount.setScale(0, java.math.RoundingMode.HALF_UP).longValue();
        if (n == 0) return "Rupees Zero Only";
        String[] ones = {"", "One", "Two", "Three", "Four", "Five", "Six", "Seven", "Eight", "Nine", "Ten", "Eleven", "Twelve",
                "Thirteen", "Fourteen", "Fifteen", "Sixteen", "Seventeen", "Eighteen", "Nineteen"};
        String[] tens = {"", "", "Twenty", "Thirty", "Forty", "Fifty", "Sixty", "Seventy", "Eighty", "Ninety"};
        long[] unit = {10000000L, 100000L, 1000L, 100L};
        String[] names = {"Crore", "Lakh", "Thousand", "Hundred"};
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < unit.length; i++) {
            long q = n / unit[i];
            if (q > 0) { b.append(below100(q, ones, tens)).append(' ').append(names[i]).append(' '); n %= unit[i]; }
        }
        if (n > 0) b.append(below100(n, ones, tens));
        return "Rupees " + b.toString().trim() + " Only";
    }

    private static String below100(long n, String[] ones, String[] tens) {
        if (n >= 100) return String.valueOf(n);
        if (n < 20) return ones[(int) n];
        return (tens[(int) n / 10] + " " + ones[(int) n % 10]).trim();
    }
}
