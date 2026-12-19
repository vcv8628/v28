package com.screenai.assistant.docs

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Writes a simple, valid .pptx (16:9, title + bullet slides) with no libraries. */
object PptxBuilder {
    class Slide(val title: String, val bullets: List<String>)

    private const val HDR = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
    private const val NS = "xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\" " +
        "xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\" " +
        "xmlns:p=\"http://schemas.openxmlformats.org/presentationml/2006/main\""
    private const val REL = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    private const val RELS_OPEN = HDR + "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">"
    private const val GRP = "<p:nvGrpSpPr><p:cNvPr id=\"1\" name=\"\"/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr><a:xfrm>" +
        "<a:off x=\"0\" y=\"0\"/><a:ext cx=\"0\" cy=\"0\"/><a:chOff x=\"0\" y=\"0\"/><a:chExt cx=\"0\" cy=\"0\"/></a:xfrm></p:grpSpPr>"

    private val THEME = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><a:theme xmlns:a=\"http://schemas.openxmlformats.org/drawingml/200" +
        "6/main\" name=\"protoV9\"><a:themeElements><a:clrScheme name=\"protoV9\"><a:dk1><a:srgbClr val=\"1B1830\"/></a:dk1><a:lt1><a:sr" +
        "gbClr val=\"FFFFFF\"/></a:lt1><a:dk2><a:srgbClr val=\"2E2946\"/></a:dk2><a:lt2><a:srgbClr val=\"F6F4FF\"/></a:lt2><a:accent1><" +
        "a:srgbClr val=\"5B4BDB\"/></a:accent1><a:accent2><a:srgbClr val=\"9B6DFF\"/></a:accent2><a:accent3><a:srgbClr val=\"2FBF71\"/>" +
        "</a:accent3><a:accent4><a:srgbClr val=\"D98E04\"/></a:accent4><a:accent5><a:srgbClr val=\"D9534F\"/></a:accent5><a:accent6><" +
        "a:srgbClr val=\"3C8DDE\"/></a:accent6><a:hlink><a:srgbClr val=\"5B4BDB\"/></a:hlink><a:folHlink><a:srgbClr val=\"9B6DFF\"/></a" +
        ":folHlink></a:clrScheme><a:fontScheme name=\"protoV9\"><a:majorFont><a:latin typeface=\"Calibri\"/><a:ea typeface=\"\"/><a:cs " +
        "typeface=\"\"/></a:majorFont><a:minorFont><a:latin typeface=\"Calibri\"/><a:ea typeface=\"\"/><a:cs typeface=\"\"/></a:minorFont" +
        "></a:fontScheme><a:fmtScheme name=\"protoV9\"><a:fillStyleLst><a:solidFill><a:schemeClr val=\"phClr\"/></a:solidFill><a:soli" +
        "dFill><a:schemeClr val=\"phClr\"/></a:solidFill><a:solidFill><a:schemeClr val=\"phClr\"/></a:solidFill></a:fillStyleLst><a:l" +
        "nStyleLst><a:ln w=\"6350\"><a:solidFill><a:schemeClr val=\"phClr\"/></a:solidFill></a:ln><a:ln w=\"12700\"><a:solidFill><a:sch" +
        "emeClr val=\"phClr\"/></a:solidFill></a:ln><a:ln w=\"19050\"><a:solidFill><a:schemeClr val=\"phClr\"/></a:solidFill></a:ln></a" +
        ":lnStyleLst><a:effectStyleLst><a:effectStyle><a:effectLst/></a:effectStyle><a:effectStyle><a:effectLst/></a:effectStyle>" +
        "<a:effectStyle><a:effectLst/></a:effectStyle></a:effectStyleLst><a:bgFillStyleLst><a:solidFill><a:schemeClr val=\"phClr\"/" +
        "></a:solidFill><a:solidFill><a:schemeClr val=\"phClr\"/></a:solidFill><a:solidFill><a:schemeClr val=\"phClr\"/></a:solidFill" +
        "></a:bgFillStyleLst></a:fmtScheme></a:themeElements></a:theme>"

    private val MASTER = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><p:sldMaster xmlns:a=\"http://schemas.openxmlformats.org/drawingml" +
        "/2006/main\" xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\" xmlns:p=\"http://schemas.openxm" +
        "lformats.org/presentationml/2006/main\"><p:cSld><p:bg><p:bgPr><a:solidFill><a:srgbClr val=\"FFFFFF\"/></a:solidFill><a:effe" +
        "ctLst/></p:bgPr></p:bg><p:spTree><p:nvGrpSpPr><p:cNvPr id=\"1\" name=\"\"/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr>" +
        "<a:xfrm><a:off x=\"0\" y=\"0\"/><a:ext cx=\"0\" cy=\"0\"/><a:chOff x=\"0\" y=\"0\"/><a:chExt cx=\"0\" cy=\"0\"/></a:xfrm></p:grpSpPr><p:" +
        "sp><p:nvSpPr><p:cNvPr id=\"4\" name=\"Accent bar\"/><p:cNvSpPr/><p:nvPr userDrawn=\"1\"/></p:nvSpPr><p:spPr><a:xfrm><a:off x=\"" +
        "0\" y=\"0\"/><a:ext cx=\"12192000\" cy=\"137160\"/></a:xfrm><a:prstGeom prst=\"rect\"><a:avLst/></a:prstGeom><a:solidFill><a:srgb" +
        "Clr val=\"5B4BDB\"/></a:solidFill><a:ln><a:noFill/></a:ln></p:spPr></p:sp><p:sp><p:nvSpPr><p:cNvPr id=\"2\" name=\"Title Plac" +
        "eholder 1\"/><p:cNvSpPr><a:spLocks noGrp=\"1\"/></p:cNvSpPr><p:nvPr><p:ph type=\"title\"/></p:nvPr></p:nvSpPr><p:spPr><a:xfrm" +
        "><a:off x=\"609600\" y=\"365760\"/><a:ext cx=\"10972800\" cy=\"1005840\"/></a:xfrm></p:spPr><p:txBody><a:bodyPr anchor=\"ctr\"/><a" +
        ":lstStyle/><a:p><a:r><a:rPr lang=\"en-US\"/><a:t>Title</a:t></a:r></a:p></p:txBody></p:sp><p:sp><p:nvSpPr><p:cNvPr id=\"3\" " +
        "name=\"Text Placeholder 2\"/><p:cNvSpPr><a:spLocks noGrp=\"1\"/></p:cNvSpPr><p:nvPr><p:ph type=\"body\" idx=\"1\"/></p:nvPr></p:" +
        "nvSpPr><p:spPr><a:xfrm><a:off x=\"609600\" y=\"1554480\"/><a:ext cx=\"10972800\" cy=\"4572000\"/></a:xfrm></p:spPr><p:txBody><a:" +
        "bodyPr/><a:lstStyle/><a:p><a:pPr lvl=\"0\"/><a:r><a:rPr lang=\"en-US\"/><a:t>Text</a:t></a:r></a:p></p:txBody></p:sp></p:spT" +
        "ree></p:cSld><p:clrMap bg1=\"lt1\" tx1=\"dk1\" bg2=\"lt2\" tx2=\"dk2\" accent1=\"accent1\" accent2=\"accent2\" accent3=\"accent3\" acc" +
        "ent4=\"accent4\" accent5=\"accent5\" accent6=\"accent6\" hlink=\"hlink\" folHlink=\"folHlink\"/><p:sldLayoutIdLst><p:sldLayoutId i" +
        "d=\"2147483649\" r:id=\"rId1\"/></p:sldLayoutIdLst><p:txStyles><p:titleStyle><a:lvl1pPr algn=\"l\"><a:defRPr sz=\"3600\" b=\"1\"><" +
        "a:solidFill><a:srgbClr val=\"5B4BDB\"/></a:solidFill><a:latin typeface=\"+mj-lt\"/></a:defRPr></a:lvl1pPr></p:titleStyle><p:" +
        "bodyStyle><a:lvl1pPr marL=\"342900\" indent=\"-342900\"><a:spcBef><a:spcPts val=\"900\"/></a:spcBef><a:buFont typeface=\"Arial\"" +
        "/><a:buChar char=\"&#8226;\"/><a:defRPr sz=\"2400\"><a:solidFill><a:srgbClr val=\"1B1830\"/></a:solidFill><a:latin typeface=\"+" +
        "mn-lt\"/></a:defRPr></a:lvl1pPr></p:bodyStyle><p:otherStyle><a:lvl1pPr><a:defRPr sz=\"1800\"/></a:lvl1pPr></p:otherStyle></" +
        "p:txStyles></p:sldMaster>"

    private val LAYOUT = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><p:sldLayout xmlns:a=\"http://schemas.openxmlformats.org/drawingml" +
        "/2006/main\" xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\" xmlns:p=\"http://schemas.openxm" +
        "lformats.org/presentationml/2006/main\" type=\"obj\" preserve=\"1\"><p:cSld name=\"Title and Content\"><p:spTree><p:nvGrpSpPr><" +
        "p:cNvPr id=\"1\" name=\"\"/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr><a:xfrm><a:off x=\"0\" y=\"0\"/><a:ext cx=\"0\" cy=\"0" +
        "\"/><a:chOff x=\"0\" y=\"0\"/><a:chExt cx=\"0\" cy=\"0\"/></a:xfrm></p:grpSpPr><p:sp><p:nvSpPr><p:cNvPr id=\"2\" name=\"Title 1\"/><p" +
        ":cNvSpPr><a:spLocks noGrp=\"1\"/></p:cNvSpPr><p:nvPr><p:ph type=\"title\"/></p:nvPr></p:nvSpPr><p:spPr/><p:txBody><a:bodyPr/" +
        "><a:lstStyle/><a:p><a:r><a:rPr lang=\"en-US\"/><a:t>Title</a:t></a:r></a:p></p:txBody></p:sp><p:sp><p:nvSpPr><p:cNvPr id=\"" +
        "3\" name=\"Content Placeholder 2\"/><p:cNvSpPr><a:spLocks noGrp=\"1\"/></p:cNvSpPr><p:nvPr><p:ph idx=\"1\"/></p:nvPr></p:nvSpPr" +
        "><p:spPr/><p:txBody><a:bodyPr/><a:lstStyle/><a:p><a:pPr lvl=\"0\"/><a:r><a:rPr lang=\"en-US\"/><a:t>Text</a:t></a:r></a:p></" +
        "p:txBody></p:sp></p:spTree></p:cSld><p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr></p:sldLayout>"

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    private fun slideXml(slide: Slide): String {
        val total = slide.bullets.sumOf { it.length }
        val size = if (total <= 350) 2400 else if (total <= 600) 2000 else 1800
        val paras = StringBuilder()
        for (b in slide.bullets) {
            paras.append("<a:p><a:r><a:rPr lang=\"en-US\" sz=\"").append(size).append("\" dirty=\"0\"/><a:t>")
                .append(esc(b)).append("</a:t></a:r></a:p>")
        }
        if (slide.bullets.isEmpty()) paras.append("<a:p><a:endParaRPr lang=\"en-US\"/></a:p>")
        return HDR + "<p:sld " + NS + "><p:cSld><p:spTree>" + GRP +
            "<p:sp><p:nvSpPr><p:cNvPr id=\"2\" name=\"Title 1\"/><p:cNvSpPr><a:spLocks noGrp=\"1\"/></p:cNvSpPr>" +
            "<p:nvPr><p:ph type=\"title\"/></p:nvPr></p:nvSpPr><p:spPr/><p:txBody><a:bodyPr/><a:lstStyle/>" +
            "<a:p><a:r><a:rPr lang=\"en-US\" dirty=\"0\"/><a:t>" + esc(slide.title) + "</a:t></a:r></a:p></p:txBody></p:sp>" +
            "<p:sp><p:nvSpPr><p:cNvPr id=\"3\" name=\"Content Placeholder 2\"/><p:cNvSpPr><a:spLocks noGrp=\"1\"/></p:cNvSpPr>" +
            "<p:nvPr><p:ph idx=\"1\"/></p:nvPr></p:nvSpPr><p:spPr/><p:txBody><a:bodyPr><a:normAutofit/></a:bodyPr><a:lstStyle/>" +
            paras + "</p:txBody></p:sp></p:spTree></p:cSld><p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr></p:sld>"
    }

    fun build(slidesIn: List<Slide>): ByteArray {
        val slides = if (slidesIn.isEmpty()) listOf(Slide("ProtoAI", emptyList())) else slidesIn
        val n = slides.size

        val ct = StringBuilder(HDR)
        ct.append("<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">")
            .append("<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>")
            .append("<Default Extension=\"xml\" ContentType=\"application/xml\"/>")
            .append("<Override PartName=\"/ppt/presentation.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.presentationml.presentation.main+xml\"/>")
            .append("<Override PartName=\"/ppt/slideMasters/slideMaster1.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.presentationml.slideMaster+xml\"/>")
            .append("<Override PartName=\"/ppt/slideLayouts/slideLayout1.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.presentationml.slideLayout+xml\"/>")
            .append("<Override PartName=\"/ppt/theme/theme1.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.theme+xml\"/>")
        for (i in 1..n) {
            ct.append("<Override PartName=\"/ppt/slides/slide").append(i)
                .append(".xml\" ContentType=\"application/vnd.openxmlformats-officedocument.presentationml.slide+xml\"/>")
        }
        ct.append("</Types>")

        val rootRels = RELS_OPEN + "<Relationship Id=\"rId1\" Type=\"$REL/officeDocument\" Target=\"ppt/presentation.xml\"/></Relationships>"

        val pres = StringBuilder(HDR)
        pres.append("<p:presentation ").append(NS).append("><p:sldMasterIdLst><p:sldMasterId id=\"2147483648\" r:id=\"rId1\"/></p:sldMasterIdLst><p:sldIdLst>")
        for (i in 1..n) pres.append("<p:sldId id=\"").append(255 + i).append("\" r:id=\"rId").append(i + 1).append("\"/>")
        pres.append("</p:sldIdLst><p:sldSz cx=\"12192000\" cy=\"6858000\"/><p:notesSz cx=\"6858000\" cy=\"9144000\"/></p:presentation>")

        val presRels = StringBuilder(RELS_OPEN)
        presRels.append("<Relationship Id=\"rId1\" Type=\"$REL/slideMaster\" Target=\"slideMasters/slideMaster1.xml\"/>")
        for (i in 1..n) presRels.append("<Relationship Id=\"rId").append(i + 1).append("\" Type=\"$REL/slide\" Target=\"slides/slide").append(i).append(".xml\"/>")
        presRels.append("<Relationship Id=\"rId").append(n + 2).append("\" Type=\"$REL/theme\" Target=\"theme/theme1.xml\"/></Relationships>")

        val masterRels = RELS_OPEN +
            "<Relationship Id=\"rId1\" Type=\"$REL/slideLayout\" Target=\"../slideLayouts/slideLayout1.xml\"/>" +
            "<Relationship Id=\"rId2\" Type=\"$REL/theme\" Target=\"../theme/theme1.xml\"/></Relationships>"
        val layoutRels = RELS_OPEN + "<Relationship Id=\"rId1\" Type=\"$REL/slideMaster\" Target=\"../slideMasters/slideMaster1.xml\"/></Relationships>"
        val slideRels = RELS_OPEN + "<Relationship Id=\"rId1\" Type=\"$REL/slideLayout\" Target=\"../slideLayouts/slideLayout1.xml\"/></Relationships>"

        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            fun add(name: String, content: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            add("[Content_Types].xml", ct.toString())
            add("_rels/.rels", rootRels)
            add("ppt/presentation.xml", pres.toString())
            add("ppt/_rels/presentation.xml.rels", presRels.toString())
            add("ppt/slideMasters/slideMaster1.xml", MASTER)
            add("ppt/slideMasters/_rels/slideMaster1.xml.rels", masterRels)
            add("ppt/slideLayouts/slideLayout1.xml", LAYOUT)
            add("ppt/slideLayouts/_rels/slideLayout1.xml.rels", layoutRels)
            add("ppt/theme/theme1.xml", THEME)
            slides.forEachIndexed { idx, s ->
                add("ppt/slides/slide" + (idx + 1) + ".xml", slideXml(s))
                add("ppt/slides/_rels/slide" + (idx + 1) + ".xml.rels", slideRels)
            }
        }
        return out.toByteArray()
    }
}
