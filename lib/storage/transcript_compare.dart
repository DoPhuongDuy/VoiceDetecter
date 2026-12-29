/// So chữ STT tạo ra với đáp án người dùng nhập: WER (theo từ), CER (theo ký tự) và chỗ sai.
/// Dart thuần (không phụ thuộc Flutter) để kiểm thử được bằng dart.exe.
library;

/// Loại khác biệt của một từ khi căn chỉnh kết quả với đáp án.
enum DiffKind { same, substituted, inserted, deleted }

/// Một bước căn chỉnh: từ trong đáp án và/hoặc từ trong kết quả.
class DiffToken {
  const DiffToken(this.kind, {this.reference, this.hypothesis});

  final DiffKind kind;

  /// Từ trong đáp án (null nếu là từ thừa trong kết quả).
  final String? reference;

  /// Từ trong kết quả (null nếu là từ đáp án bị thiếu).
  final String? hypothesis;
}

class TranscriptScore {
  const TranscriptScore({
    required this.wer,
    required this.cer,
    required this.referenceWords,
    required this.substitutions,
    required this.deletions,
    required this.insertions,
    required this.tokens,
  });

  /// Tỉ lệ lỗi theo từ: (thay + thiếu + thừa) / số từ đáp án. 0 là đúng hoàn toàn.
  final double wer;

  /// Tỉ lệ lỗi theo ký tự (bỏ dấu cách), hợp với tiếng viết liền như tiếng Nhật, Trung.
  final double cer;
  final int referenceWords;
  final int substitutions;
  final int deletions;
  final int insertions;
  final List<DiffToken> tokens;

  int get errors => substitutions + deletions + insertions;
}

/// Chuẩn hóa để so: chữ thường, bỏ dấu câu, gộp khoảng trắng. Giữ dấu tiếng Việt (vì "ma" khác "mà").
String normalizeTranscript(String text) => text
    .toLowerCase()
    .replaceAll(RegExp(r'[^\p{L}\p{N}\s]+', unicode: true), ' ')
    .replaceAll(RegExp(r'\s+'), ' ')
    .trim();

List<String> _words(String text) {
  final t = normalizeTranscript(text);
  return t.isEmpty ? const [] : t.split(' ');
}

/// Căn chỉnh hai dãy theo khoảng cách chỉnh sửa (Levenshtein) và trả về các bước.
List<DiffToken> _align(List<String> ref, List<String> hyp) {
  final n = ref.length, m = hyp.length;
  final d = List.generate(n + 1, (_) => List.filled(m + 1, 0));
  for (var i = 0; i <= n; i++) {
    d[i][0] = i;
  }
  for (var j = 0; j <= m; j++) {
    d[0][j] = j;
  }
  for (var i = 1; i <= n; i++) {
    for (var j = 1; j <= m; j++) {
      final cost = ref[i - 1] == hyp[j - 1] ? 0 : 1;
      d[i][j] = [
        d[i - 1][j] + 1,
        d[i][j - 1] + 1,
        d[i - 1][j - 1] + cost,
      ].reduce((a, b) => a < b ? a : b);
    }
  }
  final out = <DiffToken>[];
  var i = n, j = m;
  while (i > 0 || j > 0) {
    if (i > 0 &&
        j > 0 &&
        d[i][j] == d[i - 1][j - 1] + (ref[i - 1] == hyp[j - 1] ? 0 : 1)) {
      final same = ref[i - 1] == hyp[j - 1];
      out.add(
        DiffToken(
          same ? DiffKind.same : DiffKind.substituted,
          reference: ref[i - 1],
          hypothesis: hyp[j - 1],
        ),
      );
      i--;
      j--;
    } else if (i > 0 && d[i][j] == d[i - 1][j] + 1) {
      out.add(DiffToken(DiffKind.deleted, reference: ref[i - 1]));
      i--;
    } else {
      out.add(DiffToken(DiffKind.inserted, hypothesis: hyp[j - 1]));
      j--;
    }
  }
  return out.reversed.toList();
}

int _editDistance(List<String> a, List<String> b) {
  var prev = List.generate(b.length + 1, (j) => j);
  for (var i = 1; i <= a.length; i++) {
    final cur = List.filled(b.length + 1, 0)..[0] = i;
    for (var j = 1; j <= b.length; j++) {
      final cost = a[i - 1] == b[j - 1] ? 0 : 1;
      cur[j] = [
        prev[j] + 1,
        cur[j - 1] + 1,
        prev[j - 1] + cost,
      ].reduce((x, y) => x < y ? x : y);
    }
    prev = cur;
  }
  return prev[b.length];
}

/// So [hypothesis] (chữ STT) với [reference] (đáp án). Đáp án rỗng thì trả null.
TranscriptScore? compareTranscript(String reference, String hypothesis) {
  final ref = _words(reference), hyp = _words(hypothesis);
  if (ref.isEmpty) return null;
  final tokens = _align(ref, hyp);
  var s = 0, del = 0, ins = 0;
  for (final t in tokens) {
    switch (t.kind) {
      case DiffKind.substituted:
        s++;
      case DiffKind.deleted:
        del++;
      case DiffKind.inserted:
        ins++;
      case DiffKind.same:
        break;
    }
  }
  final refChars = normalizeTranscript(reference).replaceAll(' ', '').split('');
  final hypChars = normalizeTranscript(hypothesis)
      .replaceAll(' ', '')
      .split('');
  return TranscriptScore(
    wer: (s + del + ins) / ref.length,
    cer: _editDistance(refChars, hypChars) / refChars.length,
    referenceWords: ref.length,
    substitutions: s,
    deletions: del,
    insertions: ins,
    tokens: tokens,
  );
}
