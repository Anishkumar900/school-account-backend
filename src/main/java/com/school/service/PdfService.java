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

    // Transfer Certificate colours and fonts (used by the TC only)
    private static final Color TC_NAVY = new Color(22, 37, 86);
    private static final Color TC_GREY = new Color(69, 85, 108);
    private static final Color TC_TEXT = new Color(49, 65, 88);
    private static final Color TC_LINE = new Color(98, 116, 142);
    private static final BaseFont TC_REGULAR = tcFont("Regular");
    private static final BaseFont TC_SEMIBOLD = tcFont("SemiBold");
    private static final BaseFont TC_BOLD = tcFont("Bold");
    private static final BaseFont TC_HEAVY = tcFont("ExtraBold");

    private static BaseFont tcFont(String weight) {
        String name = "OpenSans-" + weight + ".ttf";
        try (java.io.InputStream in = PdfService.class.getResourceAsStream("/fonts/" + name)) {
            if (in == null) throw new IllegalStateException("Missing font " + name);
            return BaseFont.createFont(name, BaseFont.IDENTITY_H, BaseFont.EMBEDDED, true, in.readAllBytes(), null);
        } catch (java.io.IOException | DocumentException e) {
            throw new IllegalStateException("Could not load font " + name, e);
        }
    }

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

    // ---- Transfer Certificate: always exactly one A4 page ----

    /** values: the saved TC fields (dates as yyyy-mm-dd). Long text wraps, and the form shrinks until it fits. */
    public byte[] buildTransferCertificate(School s, java.util.Map<String, String> values) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Document doc = new Document(PageSize.A4, 28, 28, 28, 32);
        try {
            PdfWriter w = PdfWriter.getInstance(doc, out);
            doc.open();
            tcHeader(doc, s);
            float top = w.getVerticalPosition(true) - 18;
            float width = PageSize.A4.getWidth() - 56;
            float signatureY = 70;
            float room = top - signatureY - 40;   // keep space above the signature lines for signing
            float k = 1f;
            PdfPTable body = tcBody(values, width, k);
            while (body.getTotalHeight() > room && k > 0.4f) body = tcBody(values, width, k -= 0.04f);
            body.writeSelectedRows(0, -1, 28, top, w.getDirectContent());

            PdfPTable sign = new PdfPTable(new float[]{3f, 1f, 3f, 1f, 3f});
            sign.setTotalWidth(width);
            String[] labels = {"Office In-Charge", "Checked By", "Principal"};
            for (int i = 0; i < labels.length; i++) {
                PdfPCell c = new PdfPCell(new Phrase(labels[i], new Font(TC_SEMIBOLD, 10, Font.NORMAL, TC_TEXT)));
                c.setBorder(Rectangle.TOP);
                c.setBorderColor(TC_LINE);
                c.setHorizontalAlignment(Element.ALIGN_CENTER);
                c.setPaddingTop(5);
                sign.addCell(c);
                if (i < labels.length - 1) sign.addCell(plain());
            }
            sign.writeSelectedRows(0, -1, 28, signatureY, w.getDirectContent());
            doc.close();
        } catch (DocumentException e) {
            throw new IllegalStateException("Could not build PDF", e);
        }
        return out.toByteArray();
    }

    private PdfPTable tcBody(java.util.Map<String, String> v, float width, float k) throws DocumentException {
        Font normal = new Font(TC_REGULAR, 10.5f * k, Font.NORMAL, TC_TEXT);
        Font bold = new Font(TC_SEMIBOLD, 10.5f * k, Font.NORMAL, TC_TEXT);
        Font filled = new Font(TC_REGULAR, 10.5f * k, Font.NORMAL, Color.BLACK);
        PdfPTable t = new PdfPTable(1);
        t.setTotalWidth(width);
        t.setLockedWidth(true);

        PdfPCell title = plain();
        title.setHorizontalAlignment(Element.ALIGN_CENTER);
        Chunk heading = new Chunk("TRANSFER CERTIFICATE", new Font(TC_BOLD, 15 * k, Font.NORMAL, TC_NAVY));
        heading.setUnderline(TC_NAVY, 1.5f, 0f, -6f * k, 0f, PdfContentByte.LINE_CAP_BUTT);
        title.setPhrase(new Phrase(heading));
        title.setPaddingBottom(18 * k);
        t.addCell(title);

        tcLine(t, width, k, normal, bold, filled, "", "Admission No.", v.get("admissionNo"), "Transfer Certificate No.", v.get("tcNo"));
        tcLine(t, width, k, normal, bold, filled, "", "Date:", tcDate(v.get("date")), null, null);

        PdfPCell section = plain();
        section.setPaddingLeft(11);
        section.setPhrase(new Phrase("STUDENT DETAILS", new Font(TC_BOLD, 10.5f * k, Font.NORMAL, Color.BLACK)));
        section.setPaddingTop(8 * k);
        section.setPaddingBottom(12 * k);
        t.addCell(section);

        String[][] lines = {
                {"Name of the Student:", v.get("studentName")},
                {"Father's Name:", v.get("fatherName")},
                {"Mother's Name:", v.get("motherName")},
                {"Date of Birth (as per School Record):", tcDate(v.get("dob"))},
                {"Nationality:", v.get("nationality")},
                {"Category (Optional):", v.get("category")},
                {"Date of Admission to the School:", tcDate(v.get("admissionDate"))},
                {"Class in which the student last studied:", v.get("lastClass")},
                {"Last Examination Passed:", v.get("lastExam")},
                {"Whether the student is qualified for promotion to the next class:", v.get("qualified")},
                {"Class to which the student was promoted (if applicable):", v.get("promotedTo")},
                {"Subjects Studied:", v.get("subjects")},
                {"Total Working Days:", v.get("workingDays")},
                {"Total Attendance:", v.get("attendance")},
                {"Whether all dues have been paid:", v.get("duesPaid")},
                {"Conduct and Character:", v.get("conduct")},
                {"Reason for Leaving the School:", v.get("reason")},
                {"Date of Issue of the Certificate:", tcDate(v.get("issueDate"))},
                {"Any Other Remarks:", v.get("remarks")}};
        for (int i = 0; i < lines.length; i++)
            tcLine(t, width, k, normal, bold, filled, (i + 1) + ". ", lines[i][0], lines[i][1], null, null);
        return t;
    }

    /** "label ____value____", optionally twice on one row. Each label takes only the width it needs. */
    private void tcLine(PdfPTable body, float width, float k, Font normal, Font bold, Font filled, String number,
                        String label, String value, String label2, String value2) throws DocumentException {
        float first = new Chunk(number, bold).getWidthPoint() + new Chunk(label, normal).getWidthPoint() + 8;
        float[] widths;
        if (label2 == null) {
            widths = new float[]{first, width - first};
        } else {
            float second = new Chunk(label2, normal).getWidthPoint() + 8, gap = 18;
            float rest = width - first - second - gap;
            widths = new float[]{first, rest / 2, gap, second, rest / 2};
        }
        PdfPTable row = new PdfPTable(widths.length);
        row.setTotalWidth(widths);
        row.setLockedWidth(true);
        Phrase p = new Phrase();
        p.add(new Chunk(number, bold));
        p.add(new Chunk(label, normal));
        tcCells(row, k, p, value, filled);
        if (label2 != null) {
            row.addCell(plain());
            tcCells(row, k, new Phrase(label2, normal), value2, filled);
        }
        PdfPCell holder = new PdfPCell(row);
        holder.setBorder(Rectangle.NO_BORDER);
        holder.setPadding(0);
        holder.setPaddingBottom(11 * k);
        body.addCell(holder);
    }

    private void tcCells(PdfPTable row, float k, Phrase label, String value, Font font) {
        PdfPCell l = plain();
        l.setPhrase(label);
        l.setPadding(0);
        l.setPaddingBottom(4 * k);
        row.addCell(l);
        if (value != null && value.matches("\\d{2}/\\d{2}/\\d{4}")) {
            row.addCell(tcDateCell(k, new Font(TC_REGULAR, 10.5f * k, Font.NORMAL, TC_TEXT), value, font));
            return;
        }
        PdfPCell c = new PdfPCell(new Phrase(value == null || value.isBlank() ? " " : value, font));
        c.setBorder(Rectangle.BOTTOM);
        c.setBorderColorBottom(TC_LINE);
        c.setBorderWidthBottom(0.75f);
        c.setPadding(0);
        c.setPaddingLeft(3);
        c.setPaddingBottom(4 * k);
        row.addCell(c);
    }

    /** Centred school name and address, logo on the left, one navy rule below. */
    private void tcHeader(Document doc, School s) throws DocumentException {
        PdfPTable t = new PdfPTable(new float[]{1f, 6f, 1f});
        t.setWidthPercentage(100);
        PdfPCell logoCell = plain();
        if (s.logoUrl != null && s.logoUrl.startsWith("https://res.cloudinary.com/")) {
            try {
                Image logo = Image.getInstance(URI.create(s.logoUrl).toURL());
                logo.scaleToFit(52, 52);
                logoCell.addElement(logo);
            } catch (Exception e) {
                log.warn("Could not load logo for school {}", s.id, e);
            }
        }
        t.addCell(logoCell);
        PdfPCell mid = plain();
        mid.addElement(centered(s.name == null ? "" : s.name.toUpperCase(), new Font(TC_HEAVY, 18, Font.NORMAL, TC_NAVY), 3));
        Font small = new Font(TC_REGULAR, 10, Font.NORMAL, TC_GREY);
        if (s.address != null) mid.addElement(centered(s.address, small, 0));
        String contact = joinNonBlank("  |  ", s.registrationNo == null ? null : "Reg. No: " + s.registrationNo,
                s.phone == null ? null : "Ph: " + s.phone, s.email, s.website);
        mid.addElement(centered(contact, small, 0));
        t.addCell(mid);
        t.addCell(plain());
        doc.add(t);
        PdfPTable rule = new PdfPTable(1);
        rule.setWidthPercentage(100);
        rule.setSpacingBefore(6);
        PdfPCell r = new PdfPCell(new Phrase(" ", new Font(Font.HELVETICA, 2)));
        r.setBorder(Rectangle.BOTTOM);
        r.setBorderWidthBottom(1.5f);
        r.setBorderColorBottom(TC_NAVY);
        r.setPadding(0);
        rule.addCell(r);
        doc.add(rule);
    }

    /** A date as three short blanks: __ / __ / ____ */
    private PdfPCell tcDateCell(float k, Font slash, String date, Font font) {
        PdfPTable t = new PdfPTable(6);
        try { t.setTotalWidth(new float[]{30 * k, 12 * k, 30 * k, 12 * k, 48 * k, 1}); }
        catch (DocumentException e) { throw new IllegalStateException(e); }
        t.setLockedWidth(true);
        t.setHorizontalAlignment(Element.ALIGN_LEFT);
        String[] part = date.split("/");
        for (int i = 0; i < 6; i++) {
            boolean blank = i % 2 == 0 && i < 5;
            PdfPCell c = new PdfPCell(new Phrase(blank ? part[i / 2] : i < 4 ? "/" : " ", blank ? font : slash));
            c.setBorder(blank ? Rectangle.BOTTOM : Rectangle.NO_BORDER);
            c.setBorderColor(TC_LINE);
            c.setBorderWidthBottom(0.75f);
            c.setHorizontalAlignment(Element.ALIGN_CENTER);
            c.setPadding(0);
            c.setPaddingBottom(4 * k);
            t.addCell(c);
        }
        PdfPCell holder = new PdfPCell(t);
        holder.setBorder(Rectangle.NO_BORDER);
        holder.setPadding(0);
        return holder;
    }

    /** 2026-04-05 -> 05/04/2026 */
    private static String tcDate(String iso) {
        if (iso == null || iso.isBlank()) return "";
        return LocalDate.parse(iso).format(DateTimeFormatter.ofPattern("dd/MM/yyyy"));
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

    // ---- A4 sheet of small fee slips (1-4 students per page, optional School Copy + Student Copy) ----

    /** Everything one fee slip shows. Particulars are label / amount pairs, already formatted. */
    public record Slip(String receiptNo, String date, String mode, String remark, String paymentReason, String student, String admissionNo,
                       String className, String rollNo, List<List<String>> particulars, String paid, String duesAfter, String words) {}

    /**
     * Cut-and-hand-over slips on A4. {@code perPage} students per page (1 to 4). With {@code copies}, every student gets a
     * School Copy and a Student Copy side by side, so 2 students = 4 slips. Without it, one slip per student.
     * One student alone is shown at half-page height (copies stacked top and bottom), never stretched over the whole page.
     */
    public byte[] buildSlipSheet(School s, List<Slip> slips, int perPage, boolean copies) {
        int per = Math.max(1, Math.min(4, perPage));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Document doc = new Document(PageSize.A4, 0, 0, 0, 0);
        try {
            PdfWriter w = PdfWriter.getInstance(doc, out);
            doc.open();
            final float margin = 20, gap = 10;
            float pw = doc.getPageSize().getWidth(), ph = doc.getPageSize().getHeight();
            int rows = per == 1 ? 2 : per;                       // a single student is never stretched over the full page
            int cols = copies && per > 1 ? 2 : 1;
            float cw = (pw - 2 * margin - gap * (cols - 1)) / cols;
            float chh = (ph - 2 * margin - gap * (rows - 1)) / rows;
            PdfContentByte cb = w.getDirectContent();
            for (int i = 0; i < slips.size(); i += per) {
                if (i > 0) doc.newPage();
                for (int k = 0; k < per && i + k < slips.size(); k++) {
                    Slip slip = slips.get(i + k);
                    float top = ph - margin - k * (chh + gap);
                    if (per == 1) {          // copies (if any) stack top / bottom
                        slipBox(cb, s, slip, copies ? "SCHOOL COPY" : null, margin, top, cw, chh);
                        if (copies) slipBox(cb, s, slip, "STUDENT COPY", margin, top - chh - gap, cw, chh);
                    } else {
                        slipBox(cb, s, slip, copies ? "SCHOOL COPY" : null, margin, top, cw, chh);
                        if (copies) slipBox(cb, s, slip, "STUDENT COPY", margin + cw + gap, top, cw, chh);
                    }
                }
                w.setPageEmpty(false);   // slips are drawn straight onto the page, so tell iText the page is not blank (else newPage is skipped)
            }
            if (slips.isEmpty()) doc.add(new Paragraph(" "));
            doc.close();
        } catch (DocumentException e) {
            throw new IllegalStateException("Could not build PDF", e);
        }
        return out.toByteArray();
    }

    /** One slip, drawn inside a dashed cut-line box. Text shrinks until everything fits the box. */
    private void slipBox(PdfContentByte cb, School s, Slip x, String copyLabel, float left, float top, float width, float height)
            throws DocumentException {
        float bottom = top - height, right = left + width;
        cb.saveState();
        cb.setColorStroke(LINE);
        cb.setLineWidth(0.7f);
        cb.setLineDash(4, 3);
        cb.rectangle(left, bottom, width, height);
        cb.stroke();
        cb.restoreState();
        float pad = 7;
        for (float scale = Math.min(1.25f, Math.max(0.7f, width / 270f)); scale >= 0.45f; scale -= 0.04f) {
            ColumnText probe = slipText(cb, s, x, copyLabel, scale, width - 2 * pad);
            probe.setSimpleColumn(left + pad, bottom + pad, right - pad, top - pad);
            if (!ColumnText.hasMoreText(probe.go(true)) || scale < 0.5f) {
                ColumnText ct = slipText(cb, s, x, copyLabel, scale, width - 2 * pad);
                ct.setSimpleColumn(left + pad, bottom + pad, right - pad, top - pad);
                ct.go();
                break;
            }
        }
    }

    private ColumnText slipText(PdfContentByte cb, School s, Slip x, String copyLabel, float k, float innerWidth) {
        ColumnText ct = new ColumnText(cb);
        Font name = new Font(Font.HELVETICA, 11.5f * k, Font.BOLD, NAVY);
        Font small = new Font(Font.HELVETICA, 6.8f * k, Font.NORMAL, LINE);
        Font text = new Font(Font.HELVETICA, 8f * k);
        Font bold = new Font(Font.HELVETICA, 8f * k, Font.BOLD);
        Paragraph h = centered(s.name == null ? "" : s.name.toUpperCase(), name, 0);
        h.setLeading(13f * k);
        ct.addElement(h);
        String contact = joinNonBlank("  |  ", s.address, s.phone == null ? null : "Ph: " + s.phone);
        if (!contact.isBlank()) { Paragraph c = centered(contact, small, 2); c.setLeading(8f * k); ct.addElement(c); }
        PdfPTable title = new PdfPTable(1);
        title.setWidthPercentage(100);
        PdfPCell t = new PdfPCell(new Phrase("FEE RECEIPT" + (copyLabel == null ? "" : "  -  " + copyLabel),
                new Font(Font.HELVETICA, 8.5f * k, Font.BOLD, Color.WHITE)));
        t.setBackgroundColor(NAVY);
        t.setBorderColor(NAVY);
        t.setHorizontalAlignment(Element.ALIGN_CENTER);
        t.setPadding(2.5f * k);
        title.addCell(t);
        title.setSpacingAfter(3);
        ct.addElement(title);

        PdfPTable info = new PdfPTable(new float[]{1.15f, 2f, 1f, 1.5f});
        info.setWidthPercentage(100);
        info.setSpacingAfter(3);
        String[][] pairs = {
                {"Receipt no", x.receiptNo(), "Date", x.date()},
                {"Student", x.student(), "Adm no", x.admissionNo()},
                {"Class", x.className(), "Roll no", x.rollNo()}};
        for (String[] r : pairs) for (int c = 0; c < 4; c++) {
            PdfPCell cell = new PdfPCell(new Phrase(v(r[c]), c % 2 == 0 ? bold : text));
            cell.setPadding(1.8f * k);
            cell.setBorderColor(LINE);
            cell.setBorderWidth(0.4f);
            if (c % 2 == 0) cell.setBackgroundColor(LABEL);
            info.addCell(cell);
        }
        ct.addElement(info);

        PdfPTable fees = new PdfPTable(new float[]{3f, 1f});
        fees.setWidthPercentage(100);
        fees.setSpacingAfter(2);
        fees.addCell(slipCell("Particular", bold, Element.ALIGN_LEFT, HEAD, k));
        fees.addCell(slipCell("Amount (Rs)", bold, Element.ALIGN_RIGHT, HEAD, k));
        for (List<String> p : x.particulars()) {
            fees.addCell(slipCell(p.get(0), text, Element.ALIGN_LEFT, null, k));
            fees.addCell(slipCell(p.get(1), text, Element.ALIGN_RIGHT, null, k));
        }
        fees.addCell(slipCell("AMOUNT PAID  (" + v(x.mode()) + ")", bold, Element.ALIGN_LEFT, LABEL, k));
        fees.addCell(slipCell(x.paid(), bold, Element.ALIGN_RIGHT, LABEL, k));
        ct.addElement(fees);

        Paragraph d = new Paragraph("Balance dues after this receipt: Rs " + v(x.duesAfter()), bold);
        d.setLeading(10f * k);
        ct.addElement(d);
        Paragraph wd = new Paragraph(x.words(), new Font(Font.HELVETICA, 7f * k, Font.ITALIC));
        wd.setLeading(9f * k);
        ct.addElement(wd);
        if (x.paymentReason() != null && !x.paymentReason().isBlank()) {
            Paragraph pr = new Paragraph("Payment reason: " + x.paymentReason(), small);
            pr.setLeading(8f * k);
            ct.addElement(pr);
        }
        if (x.remark() != null && !x.remark().isBlank()) {
            Paragraph rm = new Paragraph("Remark: " + x.remark(), small);
            rm.setLeading(8f * k);
            ct.addElement(rm);
        }
        PdfPTable sig = new PdfPTable(new float[]{3f, 1f, 3f});
        sig.setWidthPercentage(100);
        sig.setSpacingBefore(14f * k);
        for (String label : new String[]{"Parent", null, "Cashier"}) {
            PdfPCell c = label == null ? plain() : new PdfPCell(new Phrase(label, new Font(Font.HELVETICA, 7f * k, Font.BOLD)));
            if (label != null) {
                c.setBorder(Rectangle.TOP);
                c.setBorderColorTop(LINE);
                c.setBorderWidthTop(0.6f);
                c.setHorizontalAlignment(Element.ALIGN_CENTER);
                c.setPaddingTop(2);
            }
            sig.addCell(c);
        }
        ct.addElement(sig);
        return ct;
    }

    private static PdfPCell slipCell(String text, Font f, int align, Color bg, float k) {
        PdfPCell c = new PdfPCell(new Phrase(v(text), f));
        c.setPadding(1.8f * k);
        c.setBorderColor(LINE);
        c.setBorderWidth(0.4f);
        c.setHorizontalAlignment(align);
        if (bg != null) c.setBackgroundColor(bg);
        return c;
    }

    // ---- admit cards ----

    /** Everything one admit card shows. subjects rows are {subject, max marks} or {subject, max marks, paper date}. */
    public record AdmitCard(String examName, String examType, String session, String examDate, String student, String admissionNo,
                            String rollNo, String className, String dob, String fatherName, String photoUrl,
                            List<List<String>> subjects) {}

    private static final DateTimeFormatter ADMIT_DATE = DateTimeFormatter.ofPattern("EEEE, dd MMM yyyy");

    public static String admitDate(LocalDate d) { return d == null ? null : d.format(ADMIT_DATE); }

    private static final DateTimeFormatter PAPER_DATE = DateTimeFormatter.ofPattern("EEE, dd MMM yyyy");

    public static String paperDate(LocalDate d) { return d == null ? "-" : d.format(PAPER_DATE); }

    /** Downloads a picture quickly (short timeouts) so one slow photo cannot hold up a whole class. Only our image host is allowed. */
    private static Image fetchImage(String url) {
        if (url == null || !url.startsWith("https://res.cloudinary.com/")) return null;
        try {
            java.net.URLConnection c = URI.create(url).toURL().openConnection();
            c.setConnectTimeout(4000);
            c.setReadTimeout(6000);
            try (java.io.InputStream in = c.getInputStream()) { return Image.getInstance(in.readAllBytes()); }
        } catch (Exception e) {
            log.warn("Could not load picture {}", url, e);
            return null;
        }
    }

    /**
     * Admit cards on A4: 1 per page (big, roomy) or 2 per page (cut along the middle). Pictures are fetched in parallel.
     * Text shrinks until a card fits its box, so a long subject list never spills over.
     */
    public byte[] buildAdmitCards(School s, List<AdmitCard> cards, int perPage) {
        int per = perPage >= 2 ? 2 : 1;
        java.util.Map<String, Image> pics = new java.util.concurrent.ConcurrentHashMap<>();
        java.util.List<String> urls = new java.util.ArrayList<>();
        urls.add(s.logoUrl);
        for (AdmitCard c : cards) urls.add(c.photoUrl());
        urls.stream().filter(u -> u != null && !u.isBlank()).distinct().parallel().forEach(u -> {
            Image img = fetchImage(u);
            if (img != null) pics.put(u, img);
        });
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Document doc = new Document(PageSize.A4, 0, 0, 0, 0);
        try {
            PdfWriter w = PdfWriter.getInstance(doc, out);
            doc.open();
            final float margin = 24, gap = 12;
            float pw = doc.getPageSize().getWidth(), ph = doc.getPageSize().getHeight();
            float cw = pw - 2 * margin;
            float chh = per == 1 ? Math.min(ph - 2 * margin, 600) : (ph - 2 * margin - gap) / 2;
            PdfContentByte cb = w.getDirectContent();
            for (int i = 0; i < cards.size(); i += per) {
                if (i > 0) doc.newPage();
                for (int k = 0; k < per && i + k < cards.size(); k++) {
                    float top = ph - margin - k * (chh + gap);
                    admitBox(cb, s, cards.get(i + k), pics, margin, top, cw, chh);
                }
                w.setPageEmpty(false);
            }
            if (cards.isEmpty()) doc.add(new Paragraph(" "));
            doc.close();
        } catch (DocumentException e) {
            throw new IllegalStateException("Could not build PDF", e);
        }
        return out.toByteArray();
    }

    private void admitBox(PdfContentByte cb, School s, AdmitCard x, java.util.Map<String, Image> pics,
                          float left, float top, float width, float height) throws DocumentException {
        float bottom = top - height, right = left + width;
        cb.saveState();
        cb.setColorStroke(NAVY);
        cb.setLineWidth(1.6f);
        cb.roundRectangle(left, bottom, width, height, 8);
        cb.stroke();
        cb.setColorStroke(GOLD);
        cb.setLineWidth(0.6f);
        cb.roundRectangle(left + 4, bottom + 4, width - 8, height - 8, 6);
        cb.stroke();
        cb.restoreState();
        float pad = 14;
        for (float scale = Math.min(1.35f, Math.max(0.8f, height / 380f)); scale >= 0.4f; scale -= 0.04f) {
            ColumnText probe = admitText(cb, s, x, pics, scale);
            probe.setSimpleColumn(left + pad, bottom + pad, right - pad, top - pad);
            if (!ColumnText.hasMoreText(probe.go(true)) || scale < 0.45f) {
                ColumnText ct = admitText(cb, s, x, pics, scale);
                ct.setSimpleColumn(left + pad, bottom + pad, right - pad, top - pad);
                ct.go();
                break;
            }
        }
    }

    private ColumnText admitText(PdfContentByte cb, School s, AdmitCard x, java.util.Map<String, Image> pics, float k) {
        ColumnText ct = new ColumnText(cb);
        Font small = new Font(Font.HELVETICA, 8f * k, Font.NORMAL, LINE);
        Font text = new Font(Font.HELVETICA, 9.5f * k);
        Font bold = new Font(Font.HELVETICA, 9.5f * k, Font.BOLD);

        // school header: logo + name + address
        PdfPTable head = new PdfPTable(new float[]{1f, 6f, 1f});
        head.setWidthPercentage(100);
        PdfPCell logo = plain();
        Image logoImg = s.logoUrl == null ? null : pics.get(s.logoUrl);
        if (logoImg != null) { Image copy = Image.getInstance(logoImg); copy.scaleToFit(44 * k, 44 * k); logo.addElement(copy); }
        head.addCell(logo);
        PdfPCell mid = plain();
        Paragraph nm = centered(s.name == null ? "" : s.name.toUpperCase(), new Font(Font.HELVETICA, 16f * k, Font.BOLD, NAVY), 0);
        nm.setLeading(18f * k);
        mid.addElement(nm);
        String contact = joinNonBlank("  |  ", s.address, s.phone == null ? null : "Ph: " + s.phone);
        if (!contact.isBlank()) { Paragraph c = centered(contact, small, 0); c.setLeading(9.5f * k); mid.addElement(c); }
        head.addCell(mid);
        head.addCell(plain());
        ct.addElement(head);

        // title ribbon + exam name
        PdfPTable ribbon = new PdfPTable(1);
        ribbon.setWidthPercentage(46);
        ribbon.setHorizontalAlignment(Element.ALIGN_CENTER);
        ribbon.setSpacingBefore(5f * k);
        PdfPCell rb = new PdfPCell(new Phrase("ADMIT CARD", new Font(Font.HELVETICA, 13f * k, Font.BOLD, Color.WHITE)));
        rb.setBackgroundColor(NAVY);
        rb.setBorderColor(GOLD);
        rb.setBorderWidth(1.2f);
        rb.setHorizontalAlignment(Element.ALIGN_CENTER);
        rb.setPadding(4f * k);
        ribbon.addCell(rb);
        ct.addElement(ribbon);
        String examLine = x.examName() + (x.examType() == null ? "" : "  (" + x.examType().replace('_', ' ').toLowerCase() + ")")
                + (x.session() == null ? "" : "   -   Session " + x.session());
        Paragraph ex = centered(examLine, new Font(Font.HELVETICA, 10.5f * k, Font.BOLD, GOLD), 4f * k);
        ex.setSpacingBefore(4f * k);
        ex.setLeading(12f * k);
        ct.addElement(ex);

        // student details with photo on the right
        PdfPTable info = new PdfPTable(new float[]{1.25f, 2.3f, 1.25f, 1.9f, 1.35f});
        info.setWidthPercentage(100);
        info.setSpacingAfter(5f * k);
        String[][] pairs = {
                {"Student name", x.student(), "Admission no", x.admissionNo()},
                {"Class", x.className(), "Roll no", x.rollNo()},
                {"Father's name", x.fatherName(), "Date of birth", x.dob()},
                {"Exam date", x.examDate(), "Session", x.session()}};
        for (int r = 0; r < pairs.length; r++) {
            for (int c = 0; c < 4; c++) {
                PdfPCell cell = new PdfPCell(new Phrase(v(pairs[r][c]), c % 2 == 0 ? bold : (c == 1 && r == 0 ? new Font(Font.HELVETICA, 10.5f * k, Font.BOLD, NAVY) : text)));
                cell.setPadding(3.2f * k);
                cell.setBorderColor(LINE);
                cell.setBorderWidth(0.5f);
                if (c % 2 == 0) cell.setBackgroundColor(LABEL);
                info.addCell(cell);
            }
            if (r == 0) {
                PdfPCell ph = new PdfPCell();
                ph.setRowspan(pairs.length);
                ph.setBorderColor(LINE);
                ph.setBorderWidth(0.5f);
                ph.setHorizontalAlignment(Element.ALIGN_CENTER);
                ph.setVerticalAlignment(Element.ALIGN_MIDDLE);
                ph.setPadding(3);
                Image pic = x.photoUrl() == null ? null : pics.get(x.photoUrl());
                if (pic != null) { Image copy = Image.getInstance(pic); copy.scaleToFit(66 * k, 84 * k); ph.addElement(copy); }
                else {
                    Paragraph np = centered("Paste\nphoto here", new Font(Font.HELVETICA, 7.5f * k, Font.NORMAL, LINE), 0);
                    ph.addElement(np);
                }
                info.addCell(ph);
            }
        }
        ct.addElement(info);

        // subjects, with a column for the invigilator to sign
        if (x.subjects() != null && !x.subjects().isEmpty()) {
            boolean dated = x.subjects().get(0).size() > 2;
            PdfPTable subs = new PdfPTable(dated ? new float[]{0.5f, 2.2f, 2.3f, 1.2f, 2.1f} : new float[]{0.5f, 3.2f, 1.2f, 2.2f});
            subs.setWidthPercentage(100);
            subs.setSpacingAfter(4f * k);
            for (String h : dated ? new String[]{"No.", "Subject", "Date", "Max marks", "Invigilator's sign"}
                    : new String[]{"No.", "Subject", "Max marks", "Invigilator's sign"}) {
                PdfPCell hc = new PdfPCell(new Phrase(h, bold));
                hc.setBackgroundColor(HEAD);
                hc.setBorderColor(LINE);
                hc.setBorderWidth(0.5f);
                hc.setPadding(2.8f * k);
                hc.setHorizontalAlignment(Element.ALIGN_CENTER);
                subs.addCell(hc);
            }
            int n = 1;
            for (List<String> row : x.subjects()) {
                String[] vals = dated ? new String[]{String.valueOf(n++), row.get(0), row.get(2), row.get(1), ""}
                        : new String[]{String.valueOf(n++), row.get(0), row.get(1), ""};
                for (int c = 0; c < vals.length; c++) {
                    PdfPCell cell = new PdfPCell(new Phrase(vals[c], text));
                    cell.setBorderColor(LINE);
                    cell.setBorderWidth(0.4f);
                    cell.setPadding(2.6f * k);
                    cell.setHorizontalAlignment(c == 1 ? Element.ALIGN_LEFT : Element.ALIGN_CENTER);
                    subs.addCell(cell);
                }
            }
            ct.addElement(subs);
        }

        Paragraph ins = new Paragraph("Instructions: 1) Bring this card to every paper.  2) Be seated 15 minutes before the exam starts.  "
                + "3) Mobile phones and electronic devices are not allowed in the hall.  4) Show this card to the invigilator on request.", small);
        ins.setLeading(9.5f * k);
        ct.addElement(ins);

        PdfPTable sig = new PdfPTable(new float[]{3f, 1f, 3f, 1f, 3f});
        sig.setWidthPercentage(100);
        sig.setSpacingBefore(16f * k);
        for (String label : new String[]{"Student's signature", null, "Class Teacher", null, "Principal"}) {
            PdfPCell c = label == null ? plain() : new PdfPCell(new Phrase(label, new Font(Font.HELVETICA, 8f * k, Font.BOLD)));
            if (label != null) {
                c.setBorder(Rectangle.TOP);
                c.setBorderColorTop(LINE);
                c.setBorderWidthTop(0.7f);
                c.setHorizontalAlignment(Element.ALIGN_CENTER);
                c.setPaddingTop(2);
            }
            sig.addCell(c);
        }
        ct.addElement(sig);
        return ct;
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
