// 用 Twemoji（CC-BY 4.0）字体画旗帜图：给系统字体缺旗帜的电视用。用法 swift flags.swift <字体> <输出目录>
import AppKit
let args = CommandLine.arguments
let provider = CGDataProvider(url: URL(fileURLWithPath: args[1]) as CFURL)!
let font = CTFontCreateWithGraphicsFont(CGFont(provider)!, 160, nil, nil)
let codes = "ac ad ae af ag ai al am ao aq ar as at au aw ax az ba bb bd be bf bg bh bi bj bl bm bn bo bq br bs bt bv bw by bz ca cc cd cf cg ch ci ck cl cm cn co cp cr cu cv cw cx cy cz de dg dj dk dm do dz ea ec ee eg eh er es et eu fi fj fk fm fo fr ga gb gd ge gf gg gh gi gl gm gn gp gq gr gs gt gu gw gy hk hm hn hr ht hu ic id ie il im in io iq ir is it je jm jo jp ke kg kh ki km kn kp kr kw ky kz la lb lc li lk lr ls lt lu lv ly ma mc md me mf mg mh mk ml mm mn mo mp mq mr ms mt mu mv mw mx my mz na nc ne nf ng ni nl no np nr nu nz om pa pe pf pg ph pk pl pm pn pr ps pt pw py qa re ro rs ru rw sa sb sc sd se sg sh si sj sk sl sm sn so sr ss st sv sx sy sz ta tc td tf tg th tj tk tl tm tn to tr tt tv tw tz ua ug um un us uy uz va vc ve vg vi vn vu wf ws xk ye yt za zm zw".split(separator: " ")
func context(_ w: Int, _ h: Int) -> CGContext { CGContext(data: nil, width: w, height: h, bitsPerComponent: 8, bytesPerRow: w * 4, space: CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)! }
var bad: [Substring] = []
for code in codes {
    let text = String(String.UnicodeScalarView(code.unicodeScalars.map { UnicodeScalar(0x1F1E6 + $0.value - 97)! }))
    let line = CTLineCreateWithAttributedString(NSAttributedString(string: text, attributes: [.init(kCTFontAttributeName as String): font]))
    guard CTLineGetGlyphCount(line) == 1 else { bad.append(code); continue }
    let c = context(300, 300); c.textPosition = CGPoint(x: 40, y: 60); CTLineDraw(line, c)
    let p = c.data!.assumingMemoryBound(to: UInt8.self)
    var x0 = 300, x1 = -1, y0 = 300, y1 = -1
    for y in 0..<300 { for x in 0..<300 where p[y * c.bytesPerRow + x * 4 + 3] > 8 { x0 = min(x0, x); x1 = max(x1, x); y0 = min(y0, y); y1 = max(y1, y) } }
    guard x1 > x0 else { bad.append(code); continue }
    let crop = c.makeImage()!.cropping(to: CGRect(x: x0, y: y0, width: x1 - x0 + 1, height: y1 - y0 + 1))!
    let w = 64, h = Int((64.0 * Double(crop.height) / Double(crop.width)).rounded())
    let o = context(w, h); o.interpolationQuality = .high; o.draw(crop, in: CGRect(x: 0, y: 0, width: w, height: h))
    try NSBitmapImageRep(cgImage: o.makeImage()!).representation(using: .png, properties: [:])!.write(to: URL(fileURLWithPath: "\(args[2])/\(code).png"))
}
print("bad", bad, "total", codes.count)
let sheet = context(1200, 260); sheet.setFillColor(CGColor(red: 0.05, green: 0.04, blue: 0.06, alpha: 1)); sheet.fill(CGRect(x: 0, y: 0, width: 1200, height: 260))
for (i, code) in "hk jp us tw sg kr de gb au cn ca fr nl ru in my th vn ph tr br ar un eu".split(separator: " ").enumerated() {
    guard let d = NSImage(contentsOfFile: "\(args[2])/\(code).png")?.cgImage(forProposedRect: nil, context: nil, hints: nil) else { continue }
    sheet.draw(d, in: CGRect(x: 20 + (i % 12) * 95, y: 150 - (i / 12) * 100, width: d.width, height: d.height))
}
try NSBitmapImageRep(cgImage: sheet.makeImage()!).representation(using: .png, properties: [:])!.write(to: URL(fileURLWithPath: "\(args[2])/../sheet.png"))
