import Foundation

/// Works out what an `rm` would remove, so Claude and the owner both see the contents and not just a name.
enum DeletePreview {
    static func isRemoval(_ command: String) -> Bool {
        command.range(of: #"(^|[\s;&|/(])(rm|rmdir|unlink|trash|srm|shred)\s"#, options: .regularExpression) != nil
    }

    /// Full paths of everything the command removes, or nil if that can't be told for certain.
    static func targets(_ command: String) -> [String]? {
        guard let parts = Policy.split(command) else { return nil }
        var folder: String?, found: [String] = []
        for p in parts {
            if p[0] == "cd" { folder = p.count == 2 ? absolute(p[1], in: folder) : nil; continue }
            let words = p[0] == "sudo" ? Array(p.dropFirst()) : p
            guard let tool = words.first, ["rm", "/bin/rm", "rmdir", "unlink", "trash", "srm", "shred"].contains(tool) else { continue }
            for a in words.dropFirst() where !a.hasPrefix("-") {
                guard let path = absolute(a, in: folder) else { return nil }
                found.append(path)
            }
        }
        return found.isEmpty ? nil : found
    }

    private static func absolute(_ path: String, in folder: String?) -> String? {
        let full = (path as NSString).expandingTildeInPath
        if full.hasPrefix("/") { return full }
        return folder.map { "\($0)/\(full)" }
    }

    static func describe(_ paths: [String]) -> String {
        paths.prefix(10).map { describe($0, all: paths) }.joined(separator: "\n\n") + (paths.count > 10 ? "\n\n…and \(paths.count - 10) more" : "")
    }

    private static func describe(_ path: String, all: [String]) -> String {
        let files = FileManager.default, name = (path as NSString).lastPathComponent
        guard let info = try? files.attributesOfItem(atPath: path) else { return "\(name): not found" }
        if info[.type] as? FileAttributeType == .typeDirectory {
            let inside = ((try? files.contentsOfDirectory(atPath: path)) ?? []).sorted()
            return "\(name): a FOLDER with \(inside.count) items\(inside.isEmpty ? "" : ": " + inside.prefix(8).joined(separator: ", "))"
        }
        guard info[.type] as? FileAttributeType == .typeRegular else { return "\(name): a link or special file" }
        let size = info[.size] as? Int ?? 0
        var lines = ["\(name) (\(ByteCountFormatter.string(fromByteCount: Int64(size), countStyle: .file)))"]
        if let start = try? FileHandle(forReadingFrom: URL(fileURLWithPath: path)).read(upToCount: 400), !start.contains(0) {
            lines += String(decoding: start, as: UTF8.self).components(separatedBy: .newlines).filter { !$0.isEmpty }.prefix(5).map { "  " + $0.prefix(90) }
        }
        let folder = (path as NSString).deletingLastPathComponent
        let twins = ((try? files.contentsOfDirectory(atPath: folder)) ?? []).sorted().filter {
            let other = "\(folder)/\($0)"
            guard $0 != name, !all.contains(other), size > 0, let a = try? files.attributesOfItem(atPath: other), a[.type] as? FileAttributeType == .typeRegular else { return false }
            return a[.size] as? Int == size && files.contentsEqual(atPath: path, andPath: other)
        }
        lines.append(twins.isEmpty ? "  No identical copy would be left in this folder" : "  Identical copy stays in: \(twins.joined(separator: ", "))")
        return lines.joined(separator: "\n")
    }
}
