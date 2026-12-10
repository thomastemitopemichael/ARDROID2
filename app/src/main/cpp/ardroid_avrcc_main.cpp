#include <algorithm>
#include <cctype>
#include <cstdint>
#include <cstring>
#include <fstream>
#include <functional>
#include <iomanip>
#include <iostream>
#include <map>
#include <memory>
#include <set>
#include <sstream>
#include <string>
#include <unistd.h>
#include <vector>

namespace ardroid_cc {

// -----------------------------------------------------------------------------
// Lexer & Diagnostics
// -----------------------------------------------------------------------------

enum class TokKind {
    Eof, Ident, Number, StringLit, CharLit,
    LParen, RParen, LBrace, RBrace, LBracket, RBracket,
    Semi, Comma, Dot,
    Plus, Minus, Star, Slash, Percent,
    Amp, Pipe, Caret, Tilde, Bang,
    Eq, EqEq, BangEq, Lt, Le, Gt, Ge,
    AmpAmp, PipePipe, PlusPlus, MinusMinus,
    Shl, Shr,
    Question, Colon,
    PlusEq, MinusEq, StarEq, SlashEq, PercentEq, AmpEq, PipeEq, CaretEq, ShlEq, ShrEq
};

struct Token {
    TokKind kind = TokKind::Eof;
    std::string text;
    long long numVal = 0;
    int line = 1;
    int col = 1;
};

struct Diagnostic {
    std::string file;
    int line = 1;
    int col = 1;
    std::string severity = "error";
    std::string message;
};

static bool parseNumberLiteral(const std::string& raw, long long& out) {
    if (raw.empty()) return false;
    try {
        size_t idx = 0;
        if (raw.size() > 2 && raw[0] == '0' && (raw[1] == 'b' || raw[1] == 'B')) {
            long long val = 0;
            for (size_t i = 2; i < raw.size(); ++i) {
                char c = raw[i];
                if (c == '0' || c == '1') val = (val << 1) | (c - '0');
                else if (c == 'u' || c == 'U' || c == 'l' || c == 'L') break;
                else return false;
            }
            out = val;
            return true;
        }
        out = std::stoll(raw, &idx, 0);
        return true;
    } catch (...) {
        return false;
    }
}

static std::string preprocessAndLex(
    const std::string& source,
    const std::string& fileName,
    const std::map<std::string, long long>& initialMacros,
    std::map<std::string, long long>& macrosOut,
    std::vector<Token>& tokens,
    std::vector<Diagnostic>& diags
) {
    macrosOut = initialMacros;
    // Standard Arduino constants
    macrosOut["HIGH"] = 1;
    macrosOut["LOW"] = 0;
    macrosOut["INPUT"] = 0;
    macrosOut["OUTPUT"] = 1;
    macrosOut["INPUT_PULLUP"] = 2;
    macrosOut["true"] = 1;
    macrosOut["false"] = 0;
    macrosOut["A0"] = 14;
    macrosOut["A1"] = 15;
    macrosOut["A2"] = 16;
    macrosOut["A3"] = 17;
    macrosOut["A4"] = 18;
    macrosOut["A5"] = 19;

    std::istringstream iss(source);
    std::string lineStr;
    int lineNo = 0;
    bool inBlockComment = false;

    while (std::getline(iss, lineStr)) {
        ++lineNo;
        size_t i = 0;
        size_t n = lineStr.size();
        while (i < n && std::isspace(static_cast<unsigned char>(lineStr[i]))) ++i;

        if (!inBlockComment && i < n && lineStr[i] == '#') {
            std::string rest = lineStr.substr(i + 1);
            std::istringstream dirStream(rest);
            std::string dir;
            dirStream >> dir;
            if (dir == "define") {
                std::string name, valTok;
                dirStream >> name >> valTok;
                if (!name.empty() && !valTok.empty()) {
                    long long v = 0;
                    if (parseNumberLiteral(valTok, v)) {
                        macrosOut[name] = v;
                    }
                }
            } else if (dir == "line") {
                int newLine = lineNo;
                if (dirStream >> newLine) {
                    lineNo = newLine - 1;
                }
            }
            continue;
        }

        while (i < n) {
            if (inBlockComment) {
                if (i + 1 < n && lineStr[i] == '*' && lineStr[i + 1] == '/') {
                    inBlockComment = false;
                    i += 2;
                } else {
                    ++i;
                }
                continue;
            }
            char c = lineStr[i];
            if (std::isspace(static_cast<unsigned char>(c))) { ++i; continue; }
            if (c == '/' && i + 1 < n && lineStr[i + 1] == '/') break;
            if (c == '/' && i + 1 < n && lineStr[i + 1] == '*') {
                inBlockComment = true;
                i += 2;
                continue;
            }

            int col = static_cast<int>(i + 1);
            if (std::isalpha(static_cast<unsigned char>(c)) || c == '_') {
                size_t start = i;
                while (i < n && (std::isalnum(static_cast<unsigned char>(lineStr[i])) || lineStr[i] == '_')) ++i;
                std::string ident = lineStr.substr(start, i - start);
                auto it = macrosOut.find(ident);
                if (it != macrosOut.end()) {
                    tokens.push_back({TokKind::Number, ident, it->second, lineNo, col});
                } else {
                    tokens.push_back({TokKind::Ident, ident, 0, lineNo, col});
                }
                continue;
            }
            if (std::isdigit(static_cast<unsigned char>(c))) {
                size_t start = i;
                while (i < n && (std::isalnum(static_cast<unsigned char>(lineStr[i])) || lineStr[i] == '_')) ++i;
                std::string numRaw = lineStr.substr(start, i - start);
                long long v = 0;
                if (!parseNumberLiteral(numRaw, v)) {
                    diags.push_back({fileName, lineNo, col, "error", "Invalid numeric literal '" + numRaw + "'"});
                }
                tokens.push_back({TokKind::Number, numRaw, v, lineNo, col});
                continue;
            }
            if (c == '"') {
                size_t start = ++i;
                std::string val;
                while (i < n && lineStr[i] != '"') {
                    if (lineStr[i] == '\\' && i + 1 < n) {
                        char esc = lineStr[++i];
                        if (esc == 'n') val.push_back('\n');
                        else if (esc == 'r') val.push_back('\r');
                        else if (esc == 't') val.push_back('\t');
                        else val.push_back(esc);
                    } else {
                        val.push_back(lineStr[i]);
                    }
                    ++i;
                }
                if (i >= n) {
                    diags.push_back({fileName, lineNo, static_cast<int>(start), "error", "Unterminated string literal"});
                } else {
                    ++i;
                }
                tokens.push_back({TokKind::StringLit, val, 0, lineNo, col});
                continue;
            }
            if (c == '\'') {
                size_t start = ++i;
                long long chVal = 0;
                if (i < n) {
                    if (lineStr[i] == '\\' && i + 1 < n) {
                        char esc = lineStr[++i];
                        chVal = (esc == 'n') ? '\n' : (esc == 'r') ? '\r' : (esc == 't') ? '\t' : esc;
                    } else {
                        chVal = static_cast<unsigned char>(lineStr[i]);
                    }
                    ++i;
                }
                if (i < n && lineStr[i] == '\'') ++i;
                else diags.push_back({fileName, lineNo, static_cast<int>(start), "error", "Malformed character literal"});
                tokens.push_back({TokKind::Number, "'c'", chVal, lineNo, col});
                continue;
            }

            std::string two = (i + 1 < n) ? lineStr.substr(i, 2) : "";
            if (i + 3 <= n) {
                std::string three = lineStr.substr(i, 3);
                if (three == "<<=") { tokens.push_back({TokKind::ShlEq, three, 0, lineNo, col}); i += 3; continue; }
                if (three == ">>=") { tokens.push_back({TokKind::ShrEq, three, 0, lineNo, col}); i += 3; continue; }
            }
            if (two == "+=") { tokens.push_back({TokKind::PlusEq, two, 0, lineNo, col}); i += 2; continue; }
            if (two == "-=") { tokens.push_back({TokKind::MinusEq, two, 0, lineNo, col}); i += 2; continue; }
            if (two == "*=") { tokens.push_back({TokKind::StarEq, two, 0, lineNo, col}); i += 2; continue; }
            if (two == "/=") { tokens.push_back({TokKind::SlashEq, two, 0, lineNo, col}); i += 2; continue; }
            if (two == "%=") { tokens.push_back({TokKind::PercentEq, two, 0, lineNo, col}); i += 2; continue; }
            if (two == "&=") { tokens.push_back({TokKind::AmpEq, two, 0, lineNo, col}); i += 2; continue; }
            if (two == "|=") { tokens.push_back({TokKind::PipeEq, two, 0, lineNo, col}); i += 2; continue; }
            if (two == "^=") { tokens.push_back({TokKind::CaretEq, two, 0, lineNo, col}); i += 2; continue; }
            if (two == "==") { tokens.push_back({TokKind::EqEq, two, 0, lineNo, col}); i += 2; continue; }
            if (two == "!=") { tokens.push_back({TokKind::BangEq, two, 0, lineNo, col}); i += 2; continue; }
            if (two == "<=") { tokens.push_back({TokKind::Le, two, 0, lineNo, col}); i += 2; continue; }
            if (two == ">=") { tokens.push_back({TokKind::Ge, two, 0, lineNo, col}); i += 2; continue; }
            if (two == "&&") { tokens.push_back({TokKind::AmpAmp, two, 0, lineNo, col}); i += 2; continue; }
            if (two == "||") { tokens.push_back({TokKind::PipePipe, two, 0, lineNo, col}); i += 2; continue; }
            if (two == "++") { tokens.push_back({TokKind::PlusPlus, two, 0, lineNo, col}); i += 2; continue; }
            if (two == "--") { tokens.push_back({TokKind::MinusMinus, two, 0, lineNo, col}); i += 2; continue; }
            if (two == "<<") { tokens.push_back({TokKind::Shl, two, 0, lineNo, col}); i += 2; continue; }
            if (two == ">>") { tokens.push_back({TokKind::Shr, two, 0, lineNo, col}); i += 2; continue; }

            TokKind singleKind = TokKind::Eof;
            switch (c) {
                case '(': singleKind = TokKind::LParen; break;
                case ')': singleKind = TokKind::RParen; break;
                case '{': singleKind = TokKind::LBrace; break;
                case '}': singleKind = TokKind::RBrace; break;
                case '[': singleKind = TokKind::LBracket; break;
                case ']': singleKind = TokKind::RBracket; break;
                case ';': singleKind = TokKind::Semi; break;
                case ',': singleKind = TokKind::Comma; break;
                case '.': singleKind = TokKind::Dot; break;
                case '+': singleKind = TokKind::Plus; break;
                case '-': singleKind = TokKind::Minus; break;
                case '*': singleKind = TokKind::Star; break;
                case '/': singleKind = TokKind::Slash; break;
                case '%': singleKind = TokKind::Percent; break;
                case '&': singleKind = TokKind::Amp; break;
                case '|': singleKind = TokKind::Pipe; break;
                case '^': singleKind = TokKind::Caret; break;
                case '~': singleKind = TokKind::Tilde; break;
                case '!': singleKind = TokKind::Bang; break;
                case '=': singleKind = TokKind::Eq; break;
                case '<': singleKind = TokKind::Lt; break;
                case '>': singleKind = TokKind::Gt; break;
                case '?': singleKind = TokKind::Question; break;
                case ':': singleKind = TokKind::Colon; break;
                default:
                    diags.push_back({fileName, lineNo, col, "error", std::string("Unexpected character '") + c + "'"});
                    break;
            }
            if (singleKind != TokKind::Eof) {
                tokens.push_back({singleKind, std::string(1, c), 0, lineNo, col});
            }
            ++i;
        }
    }
    tokens.push_back({TokKind::Eof, "", 0, std::max(1, lineNo), 1});
    return fileName;
}

// -----------------------------------------------------------------------------
// Compact AST for Freestanding Embedded C / Arduino Subset
// -----------------------------------------------------------------------------

struct Expr {
    enum class Kind { Num, Var, StringLit, Call, Unary, Binary, Ternary, Index };
    Kind kind = Kind::Num;
    long long numVal = 0;
    std::string name;
    std::string op;
    std::vector<Expr> args;
    std::vector<Expr> children; // [0] for unary, [0],[1] for binary
};

struct Stmt {
    enum class Kind { Empty, Block, VarDecl, Assign, ExprStmt, If, While, For, Return, DoWhile, Switch, Break, Continue, Case, Default, AssignIndex };
    Kind kind = Kind::Empty;
    int line = 1;
    int col = 1;
    std::string varName;
    Expr expr;
    std::vector<Stmt> body;
    std::vector<Stmt> elseBody;
    std::unique_ptr<Stmt> initStmt;
    std::unique_ptr<Stmt> stepStmt;
    // Arrays / pointers: `T name[size] = {...}`, `T* name`, and the subscript of `name[index] = value`.
    bool isChar = false;      // plain `char` scalar (printed as a character)
    bool isArray = false;     // declared with [...]
    bool hasSize = false;     // [N] given (otherwise size comes from the initializer)
    bool isPtr = false;
    int elemBytes = 2;        // 1 for char/byte/uint8_t/bool, otherwise 2
    Expr index;               // array size (VarDecl) or subscript (AssignIndex)
    std::vector<Expr> initList;
};

struct FuncDecl {
    std::string name;
    int line = 1;
    std::vector<std::string> params;
    std::vector<int> paramPtr; // 0 = plain value, otherwise element size in bytes of the pointed-to data
    std::vector<Stmt> body;
};

struct Program {
    std::vector<Stmt> globals;
    std::vector<FuncDecl> functions;
};

class Parser {
public:
    Parser(const std::vector<Token>& toks, const std::string& file, std::vector<Diagnostic>& diags)
        : toks_(toks), file_(file), diags_(diags) {}

    Program parseProgram() {
        Program prog;
        while (!atEnd()) {
            if (peek().kind == TokKind::Semi) { advance(); continue; } // stray ';' (e.g. after a function body or struct)
            // Skip qualifiers like const, unsigned, static, volatile
            while (peek().kind == TokKind::Ident && isQualifierOrModifier(peek().text)) {
                advance();
            }
            if (atEnd()) break;
            if (!isTypeKeyword(peek().text)) {
                err(peek(), "Expected top-level declaration or function definition, found '" + peek().text + "'");
                synchronizeTopLevel();
                continue;
            }
            std::string typeName = advance().text; // type
            bool isPtr = false;
            while (peek().kind == TokKind::Star || peek().kind == TokKind::Amp) { if (peek().kind == TokKind::Star) isPtr = true; advance(); }
            if (peek().kind != TokKind::Ident) {
                err(peek(), "Expected identifier after type");
                synchronizeTopLevel();
                continue;
            }
            Token nameTok = advance();
            if (peek().kind == TokKind::LParen) {
                FuncDecl fn;
                fn.name = nameTok.text;
                fn.line = nameTok.line;
                advance(); // (
                if (peek().kind != TokKind::RParen) {
                    while (!atEnd()) {
                        while (peek().kind == TokKind::Ident && isQualifierOrModifier(peek().text)) advance();
                        std::string ptype = "int";
                        if (peek().kind == TokKind::Ident && isTypeKeyword(peek().text)) ptype = advance().text;
                        bool pptr = false;
                        while (peek().kind == TokKind::Star || peek().kind == TokKind::Amp) { if (peek().kind == TokKind::Star) pptr = true; advance(); }
                        if (peek().kind == TokKind::Ident) {
                            fn.params.push_back(advance().text);
                            if (peek().kind == TokKind::LBracket) { advance(); if (peek().kind == TokKind::Number) advance(); expect(TokKind::RBracket, "Expected ']'"); pptr = true; }
                            fn.paramPtr.push_back(pptr ? elemBytesOf(ptype) : 0);
                        }
                        if (peek().kind == TokKind::Comma) advance();
                        else break;
                    }
                }
                expect(TokKind::RParen, "Expected ')' after parameter list");
                if (peek().kind == TokKind::Semi) {
                    advance(); // forward prototype declaration
                } else {
                    expect(TokKind::LBrace, "Expected '{' to begin function body");
                    fn.body = parseBlockBody();
                    prog.functions.push_back(std::move(fn));
                }
            } else {
                // One or more declarators: `int a = 1, b[4], *c;`
                Token cur = nameTok;
                bool curPtr = isPtr;
                while (true) {
                    prog.globals.push_back(parseVarDeclRest(typeName, curPtr, cur));
                    if (peek().kind == TokKind::Comma) {
                        advance();
                        curPtr = false;
                        while (peek().kind == TokKind::Star) { curPtr = true; advance(); }
                        if (peek().kind != TokKind::Ident) { err(peek(), "Expected variable name"); break; }
                        cur = advance();
                        continue;
                    }
                    break;
                }
                expect(TokKind::Semi, "Expected ';' after global variable declaration");
            }
        }
        return prog;
    }

private:
    const std::vector<Token>& toks_;
    std::string file_;
    std::vector<Diagnostic>& diags_;
    size_t pos_ = 0;

    static int elemBytesOf(const std::string& t) {
        return (t == "char" || t == "byte" || t == "uint8_t" || t == "int8_t" || t == "bool" || t == "boolean") ? 1 : 2;
    }

    // After the name of a declaration: optional [size], optional initializer ({list}, string or expression).
    Stmt parseVarDeclRest(const std::string& typeName, bool isPtr, const Token& nm) {
        Stmt s;
        s.kind = Stmt::Kind::VarDecl;
        s.line = nm.line; s.col = nm.col; s.varName = nm.text;
        s.elemBytes = elemBytesOf(typeName);
        s.isPtr = isPtr;
        if (peek().kind == TokKind::LBracket) {
            advance();
            s.isArray = true;
            if (peek().kind != TokKind::RBracket) { s.index = parseExpr(); s.hasSize = true; }
            expect(TokKind::RBracket, "Expected ']'");
        }
        s.isChar = (typeName == "char" && !isPtr && !s.isArray);
        s.expr.kind = Expr::Kind::Num;
        s.expr.numVal = 0;
        if (peek().kind == TokKind::Eq) {
            advance();
            if (peek().kind == TokKind::LBrace) {
                advance();
                while (!atEnd() && peek().kind != TokKind::RBrace) {
                    s.initList.push_back(parseExpr());
                    if (peek().kind == TokKind::Comma) advance(); else break;
                }
                expect(TokKind::RBrace, "Expected '}' after initializer list");
                if (!s.isArray) err(nm, "Initializer list for a non-array variable");
            } else {
                s.expr = parseExpr();
            }
        }
        return s;
    }

    const Token& peek(size_t offset = 0) const {
        if (pos_ + offset >= toks_.size()) return toks_.back();
        return toks_[pos_ + offset];
    }
    const Token& advance() {
        const Token& t = peek();
        if (pos_ + 1 < toks_.size()) ++pos_;
        return t;
    }
    bool atEnd() const { return peek().kind == TokKind::Eof; }

    void err(const Token& t, const std::string& msg) {
        if (diags_.size() < 40) {
            diags_.push_back({file_, t.line, t.col, "error", msg});
        }
    }

    bool expect(TokKind k, const std::string& msg) {
        if (peek().kind == k) { advance(); return true; }
        err(peek(), msg + " before '" + peek().text + "'");
        return false;
    }

    static bool isQualifierOrModifier(const std::string& s) {
        return s == "const" || s == "static" || s == "volatile" || s == "inline" ||
               s == "unsigned" || s == "signed" || s == "extern" || s == "constexpr";
    }

    static bool isTypeKeyword(const std::string& s) {
        return s == "void" || s == "int" || s == "long" || s == "short" || s == "char" ||
               s == "bool" || s == "boolean" || s == "byte" || s == "word" ||
               s == "uint8_t" || s == "int8_t" || s == "uint16_t" || s == "int16_t" ||
               s == "uint32_t" || s == "int32_t" || s == "size_t" || s == "float" || s == "double";
    }

    void synchronizeTopLevel() {
        while (!atEnd() && peek().kind != TokKind::Semi && peek().kind != TokKind::RBrace) advance();
        if (!atEnd()) advance();
    }

    std::vector<Stmt> parseBlockBody() {
        std::vector<Stmt> list;
        while (!atEnd() && peek().kind != TokKind::RBrace) {
            list.push_back(parseStmt());
        }
        expect(TokKind::RBrace, "Expected '}' at end of block");
        return list;
    }

    Stmt parseStmt() {
        if (peek().kind == TokKind::Semi) { advance(); return {}; }
        if (peek().kind == TokKind::LBrace) {
            Stmt b;
            b.kind = Stmt::Kind::Block;
            b.line = peek().line;
            advance();
            b.body = parseBlockBody();
            return b;
        }
        if (peek().kind == TokKind::Ident && peek().text == "if") {
            Stmt s; s.kind = Stmt::Kind::If; s.line = peek().line; advance();
            expect(TokKind::LParen, "Expected '(' after 'if'");
            s.expr = parseExpr();
            expect(TokKind::RParen, "Expected ')' after 'if' condition");
            if (peek().kind == TokKind::LBrace) { advance(); s.body = parseBlockBody(); }
            else s.body.push_back(parseStmt());
            if (peek().kind == TokKind::Ident && peek().text == "else") {
                advance();
                if (peek().kind == TokKind::LBrace) { advance(); s.elseBody = parseBlockBody(); }
                else s.elseBody.push_back(parseStmt());
            }
            return s;
        }
        if (peek().kind == TokKind::Ident && peek().text == "while") {
            Stmt s; s.kind = Stmt::Kind::While; s.line = peek().line; advance();
            expect(TokKind::LParen, "Expected '(' after 'while'");
            s.expr = parseExpr();
            expect(TokKind::RParen, "Expected ')' after 'while' condition");
            if (peek().kind == TokKind::LBrace) { advance(); s.body = parseBlockBody(); }
            else s.body.push_back(parseStmt());
            return s;
        }
        if (peek().kind == TokKind::Ident && peek().text == "for") {
            Stmt s; s.kind = Stmt::Kind::For; s.line = peek().line; advance();
            expect(TokKind::LParen, "Expected '(' after 'for'");
            if (peek().kind != TokKind::Semi) {
                s.initStmt = std::make_unique<Stmt>(parseStmtNoSemiOrWithSemi(true));
            } else {
                advance();
            }
            if (peek().kind != TokKind::Semi) s.expr = parseExpr();
            else { s.expr.kind = Expr::Kind::Num; s.expr.numVal = 1; }
            expect(TokKind::Semi, "Expected ';' after 'for' condition");
            if (peek().kind != TokKind::RParen) {
                s.stepStmt = std::make_unique<Stmt>(parseStmtNoSemiOrWithSemi(false));
            }
            expect(TokKind::RParen, "Expected ')' after 'for' step");
            if (peek().kind == TokKind::LBrace) { advance(); s.body = parseBlockBody(); }
            else s.body.push_back(parseStmt());
            return s;
        }
        if (peek().kind == TokKind::Ident && peek().text == "do") {
            Stmt s; s.kind = Stmt::Kind::DoWhile; s.line = peek().line; advance();
            if (peek().kind == TokKind::LBrace) { advance(); s.body = parseBlockBody(); }
            else s.body.push_back(parseStmt());
            if (peek().kind == TokKind::Ident && peek().text == "while") advance();
            else err(peek(), "Expected 'while' after 'do' body");
            expect(TokKind::LParen, "Expected '(' after 'while'");
            s.expr = parseExpr();
            expect(TokKind::RParen, "Expected ')' after 'while' condition");
            expect(TokKind::Semi, "Expected ';' after do-while");
            return s;
        }
        if (peek().kind == TokKind::Ident && peek().text == "switch") {
            Stmt s; s.kind = Stmt::Kind::Switch; s.line = peek().line; advance();
            expect(TokKind::LParen, "Expected '(' after 'switch'");
            s.expr = parseExpr();
            expect(TokKind::RParen, "Expected ')' after 'switch' value");
            expect(TokKind::LBrace, "Expected '{' after switch");
            s.body = parseBlockBody();
            return s;
        }
        if (peek().kind == TokKind::Ident && peek().text == "case") {
            Stmt s; s.kind = Stmt::Kind::Case; s.line = peek().line; advance();
            s.expr = parseLogicalOr();
            expect(TokKind::Colon, "Expected ':' after case label");
            return s;
        }
        if (peek().kind == TokKind::Ident && peek().text == "default") {
            Stmt s; s.kind = Stmt::Kind::Default; s.line = peek().line; advance();
            expect(TokKind::Colon, "Expected ':' after 'default'");
            return s;
        }
        if (peek().kind == TokKind::Ident && peek().text == "break") {
            Stmt s; s.kind = Stmt::Kind::Break; s.line = peek().line; s.col = peek().col; advance();
            expect(TokKind::Semi, "Expected ';' after 'break'");
            return s;
        }
        if (peek().kind == TokKind::Ident && peek().text == "continue") {
            Stmt s; s.kind = Stmt::Kind::Continue; s.line = peek().line; s.col = peek().col; advance();
            expect(TokKind::Semi, "Expected ';' after 'continue'");
            return s;
        }
        if (peek().kind == TokKind::Ident && peek().text == "return") {
            Stmt s; s.kind = Stmt::Kind::Return; s.line = peek().line; advance();
            if (peek().kind != TokKind::Semi) s.expr = parseExpr();
            expect(TokKind::Semi, "Expected ';' after return");
            return s;
        }
        return parseStmtNoSemiOrWithSemi(true);
    }

    Stmt parseStmtNoSemiOrWithSemi(bool expectSemi) {
        while (peek().kind == TokKind::Ident && isQualifierOrModifier(peek().text)) advance();
        // `word` is both an Arduino type and a popular variable name: it only starts a declaration when a name or '*' follows.
        const bool wordAsVar = peek().kind == TokKind::Ident && peek().text == "word" &&
                               peek(1).kind != TokKind::Ident && peek(1).text != "*";
        if (peek().kind == TokKind::Ident && isTypeKeyword(peek().text) && !wordAsVar) {
            std::string typeName = advance().text;
            std::vector<Stmt> decls;
            while (true) {
                bool isPtr = false;
                while (peek().kind == TokKind::Star || peek().kind == TokKind::Amp) { if (peek().kind == TokKind::Star) isPtr = true; advance(); }
                if (peek().kind != TokKind::Ident) {
                    err(peek(), "Expected variable name");
                    break;
                }
                Token nm = advance();
                decls.push_back(parseVarDeclRest(typeName, isPtr, nm));
                if (peek().kind == TokKind::Comma) { advance(); continue; }
                break;
            }
            if (expectSemi) expect(TokKind::Semi, "Expected ';' after variable declaration");
            if (decls.size() == 1) return std::move(decls[0]);
            Stmt blk;
            blk.kind = Stmt::Kind::Block;
            blk.body = std::move(decls);
            return blk;
        }
        // name[index] = value;   name[index] += value;   name[index]++;
        if (peek().kind == TokKind::Ident && peek(1).kind == TokKind::LBracket) {
            size_t save = pos_;
            Token nm = advance();
            advance(); // [
            Expr idx = parseExpr();
            if (peek().kind == TokKind::RBracket) {
                advance();
                auto compound = [](TokKind k) -> const char* {
                    switch (k) {
                        case TokKind::PlusEq: return "+"; case TokKind::MinusEq: return "-"; case TokKind::StarEq: return "*";
                        case TokKind::SlashEq: return "/"; case TokKind::PercentEq: return "%"; case TokKind::AmpEq: return "&";
                        case TokKind::PipeEq: return "|"; case TokKind::CaretEq: return "^"; case TokKind::ShlEq: return "<<";
                        case TokKind::ShrEq: return ">>"; default: return nullptr;
                    }
                };
                Expr elem;
                elem.kind = Expr::Kind::Index; elem.name = nm.text; elem.children = {idx};
                bool ok = false;
                Stmt as;
                as.kind = Stmt::Kind::AssignIndex;
                as.line = nm.line; as.col = nm.col; as.varName = nm.text; as.index = idx;
                if (peek().kind == TokKind::Eq) {
                    advance(); as.expr = parseExpr(); ok = true;
                } else if (compound(peek().kind) != nullptr) {
                    const char* op = compound(advance().kind);
                    Expr rhs = parseExpr();
                    as.expr = {Expr::Kind::Binary, 0, "", op, {}, {elem, rhs}}; ok = true;
                } else if (peek().kind == TokKind::PlusPlus || peek().kind == TokKind::MinusMinus) {
                    Token op = advance();
                    Expr one{Expr::Kind::Num, 1, "", "", {}, {}};
                    as.expr = {Expr::Kind::Binary, 0, "", (op.kind == TokKind::PlusPlus) ? "+" : "-", {}, {elem, one}}; ok = true;
                }
                if (ok) {
                    if (expectSemi) expect(TokKind::Semi, "Expected ';' after assignment");
                    return as;
                }
            }
            pos_ = save; // not an assignment: parse as an ordinary expression statement
        }
        if (peek().kind == TokKind::Ident && peek(1).kind == TokKind::Eq) {
            Token nm = advance();
            advance(); // =
            Stmt s;
            s.kind = Stmt::Kind::Assign;
            s.line = nm.line; s.col = nm.col; s.varName = nm.text;
            s.expr = parseExpr();
            if (expectSemi) expect(TokKind::Semi, "Expected ';' after assignment");
            return s;
        }
        if (peek().kind == TokKind::Ident && (peek(1).kind == TokKind::PlusPlus || peek(1).kind == TokKind::MinusMinus)) {
            Token nm = advance();
            Token op = advance();
            Stmt s;
            s.kind = Stmt::Kind::Assign;
            s.line = nm.line; s.col = nm.col; s.varName = nm.text;
            Expr lhs{Expr::Kind::Var, 0, nm.text, "", {}, {}};
            Expr one{Expr::Kind::Num, 1, "", "", {}, {}};
            s.expr = {Expr::Kind::Binary, 0, "", (op.kind == TokKind::PlusPlus) ? "+" : "-", {}, {lhs, one}};
            if (expectSemi) expect(TokKind::Semi, "Expected ';'");
            return s;
        }
        {
            auto compoundOp = [](TokKind k) -> const char* {
                switch (k) {
                    case TokKind::PlusEq: return "+";
                    case TokKind::MinusEq: return "-";
                    case TokKind::StarEq: return "*";
                    case TokKind::SlashEq: return "/";
                    case TokKind::PercentEq: return "%";
                    case TokKind::AmpEq: return "&";
                    case TokKind::PipeEq: return "|";
                    case TokKind::CaretEq: return "^";
                    case TokKind::ShlEq: return "<<";
                    case TokKind::ShrEq: return ">>";
                    default: return nullptr;
                }
            };
            if (peek().kind == TokKind::Ident && compoundOp(peek(1).kind) != nullptr) {
                Token nm = advance();
                const char* op = compoundOp(advance().kind);
                Stmt cs;
                cs.kind = Stmt::Kind::Assign;
                cs.line = nm.line; cs.col = nm.col; cs.varName = nm.text;
                Expr rhs = parseExpr();
                Expr lhs{Expr::Kind::Var, 0, nm.text, "", {}, {}};
                cs.expr = {Expr::Kind::Binary, 0, "", op, {}, {lhs, rhs}};
                if (expectSemi) expect(TokKind::Semi, "Expected ';' after assignment");
                return cs;
            }
            if ((peek().kind == TokKind::PlusPlus || peek().kind == TokKind::MinusMinus) && peek(1).kind == TokKind::Ident) {
                Token op = advance();
                Token nm = advance();
                Stmt ps;
                ps.kind = Stmt::Kind::Assign;
                ps.line = nm.line; ps.col = nm.col; ps.varName = nm.text;
                Expr lhs{Expr::Kind::Var, 0, nm.text, "", {}, {}};
                Expr one{Expr::Kind::Num, 1, "", "", {}, {}};
                ps.expr = {Expr::Kind::Binary, 0, "", (op.kind == TokKind::PlusPlus) ? "+" : "-", {}, {lhs, one}};
                if (expectSemi) expect(TokKind::Semi, "Expected ';'");
                return ps;
            }
        }
        Stmt s;
        s.kind = Stmt::Kind::ExprStmt;
        s.line = peek().line; s.col = peek().col;
        s.expr = parseExpr();
        if (expectSemi) expect(TokKind::Semi, "Expected ';' after expression");
        return s;
    }

    Expr parseExpr() { return parseTernary(); }

    Expr parseTernary() {
        Expr cond = parseLogicalOr();
        if (peek().kind == TokKind::Question) {
            advance();
            Expr a = parseExpr();
            expect(TokKind::Colon, "Expected ':' in conditional expression");
            Expr b = parseTernary();
            Expr t;
            t.kind = Expr::Kind::Ternary;
            t.children.push_back(std::move(cond));
            t.children.push_back(std::move(a));
            t.children.push_back(std::move(b));
            return t;
        }
        return cond;
    }

    Expr parseLogicalOr() {
        Expr left = parseLogicalAnd();
        while (peek().kind == TokKind::PipePipe) {
            std::string op = advance().text;
            Expr r = parseLogicalAnd();
            left = {Expr::Kind::Binary, 0, "", op, {}, {left, r}};
        }
        return left;
    }
    Expr parseLogicalAnd() {
        Expr left = parseBitOr();
        while (peek().kind == TokKind::AmpAmp) {
            std::string op = advance().text;
            Expr r = parseBitOr();
            left = {Expr::Kind::Binary, 0, "", op, {}, {left, r}};
        }
        return left;
    }
    Expr parseBitOr() {
        Expr left = parseBitXor();
        while (peek().kind == TokKind::Pipe) {
            std::string op = advance().text;
            Expr r = parseBitXor();
            left = {Expr::Kind::Binary, 0, "", op, {}, {left, r}};
        }
        return left;
    }
    Expr parseBitXor() {
        Expr left = parseBitAnd();
        while (peek().kind == TokKind::Caret) {
            std::string op = advance().text;
            Expr r = parseBitAnd();
            left = {Expr::Kind::Binary, 0, "", op, {}, {left, r}};
        }
        return left;
    }
    Expr parseBitAnd() {
        Expr left = parseEquality();
        while (peek().kind == TokKind::Amp) {
            std::string op = advance().text;
            Expr r = parseEquality();
            left = {Expr::Kind::Binary, 0, "", op, {}, {left, r}};
        }
        return left;
    }
    Expr parseEquality() {
        Expr left = parseRelational();
        while (peek().kind == TokKind::EqEq || peek().kind == TokKind::BangEq) {
            std::string op = advance().text;
            Expr r = parseRelational();
            left = {Expr::Kind::Binary, 0, "", op, {}, {left, r}};
        }
        return left;
    }
    Expr parseRelational() {
        Expr left = parseShift();
        while (peek().kind == TokKind::Lt || peek().kind == TokKind::Le ||
               peek().kind == TokKind::Gt || peek().kind == TokKind::Ge) {
            std::string op = advance().text;
            Expr r = parseShift();
            left = {Expr::Kind::Binary, 0, "", op, {}, {left, r}};
        }
        return left;
    }
    Expr parseShift() {
        Expr left = parseAdd();
        while (peek().kind == TokKind::Shl || peek().kind == TokKind::Shr) {
            std::string op = advance().text;
            Expr r = parseAdd();
            left = {Expr::Kind::Binary, 0, "", op, {}, {left, r}};
        }
        return left;
    }
    Expr parseAdd() {
        Expr left = parseMul();
        while (peek().kind == TokKind::Plus || peek().kind == TokKind::Minus) {
            std::string op = advance().text;
            Expr r = parseMul();
            left = {Expr::Kind::Binary, 0, "", op, {}, {left, r}};
        }
        return left;
    }
    Expr parseMul() {
        Expr left = parseUnary();
        while (peek().kind == TokKind::Star || peek().kind == TokKind::Slash || peek().kind == TokKind::Percent) {
            std::string op = advance().text;
            Expr r = parseUnary();
            left = {Expr::Kind::Binary, 0, "", op, {}, {left, r}};
        }
        return left;
    }
    Expr parseUnary() {
        // C-style cast such as (uint8_t)x or (int)(a + b): types are all 16-bit here, so just skip it.
        if (peek().kind == TokKind::LParen && peek(1).kind == TokKind::Ident &&
            (isTypeKeyword(peek(1).text) || isQualifierOrModifier(peek(1).text))) {
            size_t k = 1;
            bool isUnsigned = false, isChar = false, isByte = false;
            while (peek(k).kind == TokKind::Ident && (isTypeKeyword(peek(k).text) || isQualifierOrModifier(peek(k).text))) {
                const std::string& tn = peek(k).text;
                if (tn == "unsigned") isUnsigned = true;
                if (tn == "char") isChar = true;
                if (tn == "uint8_t" || tn == "byte") isByte = true;
                ++k;
            }
            while (peek(k).kind == TokKind::Star) ++k;
            if (peek(k).kind == TokKind::RParen) {
                bool mask8 = isByte || (isUnsigned && isChar);
                pos_ = std::min(pos_ + k + 1, toks_.size() - 1);
                Expr inner = parseUnary();
                if (mask8) {
                    Expr ff{Expr::Kind::Num, 255, "", "", {}, {}};
                    return {Expr::Kind::Binary, 0, "", "&", {}, {inner, ff}};
                }
                return inner;
            }
        }
        if (peek().kind == TokKind::Minus || peek().kind == TokKind::Bang || peek().kind == TokKind::Tilde) {
            std::string op = advance().text;
            Expr e = parseUnary();
            return {Expr::Kind::Unary, 0, "", op, {}, {e}};
        }
        return parsePrimary();
    }
    Expr parsePrimary() {
        if (peek().kind == TokKind::Number) {
            Token t = advance();
            Expr numExpr{Expr::Kind::Num, t.numVal, "", "", {}, {}};
            if (t.text == "'c'") numExpr.name = "char";
            return numExpr;
        }
        if (peek().kind == TokKind::StringLit) {
            Token t = advance();
            return {Expr::Kind::StringLit, 0, t.text, "", {}, {}};
        }
        if (peek().kind == TokKind::LParen) {
            advance();
            Expr inner = parseExpr();
            expect(TokKind::RParen, "Expected ')'");
            return inner;
        }
        if (peek().kind == TokKind::Ident) {
            std::string name = advance().text;
            while (peek().kind == TokKind::Dot && peek(1).kind == TokKind::Ident) {
                advance();
                name += "." + advance().text;
            }
            if (peek().kind == TokKind::LParen) {
                advance();
                Expr call;
                call.kind = Expr::Kind::Call;
                call.name = name;
                if (peek().kind != TokKind::RParen) {
                    while (!atEnd()) {
                        call.args.push_back(parseExpr());
                        if (peek().kind == TokKind::Comma) advance();
                        else break;
                    }
                }
                expect(TokKind::RParen, "Expected ')' after function arguments");
                return call;
            }
            if (peek().kind == TokKind::LBracket) {
                advance();
                Expr idx = parseExpr();
                expect(TokKind::RBracket, "Expected ']'");
                Expr ix;
                ix.kind = Expr::Kind::Index; ix.name = name; ix.children = {idx};
                return ix;
            }
            return {Expr::Kind::Var, 0, name, "", {}, {}};
        }
        err(peek(), "Expected expression, found '" + peek().text + "'");
        advance();
        return {Expr::Kind::Num, 0, "", "", {}, {}};
    }
};

// -----------------------------------------------------------------------------
// Intel HEX & UF2 Formatters
// -----------------------------------------------------------------------------

static std::string toHexByte(uint8_t b) {
    char buf[4];
    std::snprintf(buf, sizeof(buf), "%02X", b);
    return buf;
}

static std::string emitIntelHex(const std::vector<uint8_t>& bin) {
    std::ostringstream out;
    uint16_t currentHighAddr = 0;
    for (size_t offset = 0; offset < bin.size(); offset += 16) {
        uint16_t high = static_cast<uint16_t>(offset >> 16);
        if (high != currentHighAddr) {
            currentHighAddr = high;
            uint8_t h1 = static_cast<uint8_t>((high >> 8) & 0xFF);
            uint8_t h0 = static_cast<uint8_t>(high & 0xFF);
            uint8_t csum = static_cast<uint8_t>(-(2 + 0 + 0 + 4 + h1 + h0));
            out << ":02000004" << toHexByte(h1) << toHexByte(h0) << toHexByte(csum) << "\r\n";
        }
        size_t chunk = std::min<size_t>(16, bin.size() - offset);
        uint16_t lowAddr = static_cast<uint16_t>(offset & 0xFFFF);
        uint8_t aHi = static_cast<uint8_t>((lowAddr >> 8) & 0xFF);
        uint8_t aLo = static_cast<uint8_t>(lowAddr & 0xFF);
        uint8_t sum = static_cast<uint8_t>(chunk + aHi + aLo + 0);
        out << ":" << toHexByte(static_cast<uint8_t>(chunk)) << toHexByte(aHi) << toHexByte(aLo) << "00";
        for (size_t j = 0; j < chunk; ++j) {
            uint8_t v = bin[offset + j];
            sum = static_cast<uint8_t>(sum + v);
            out << toHexByte(v);
        }
        uint8_t csum = static_cast<uint8_t>(-sum);
        out << toHexByte(csum) << "\r\n";
    }
    out << ":00000001FF\r\n";
    return out.str();
}

static std::vector<uint8_t> buildUf2(const std::vector<uint8_t>& bin, uint32_t baseAddr, uint32_t familyId) {
    constexpr size_t kPayloadPerBlock = 256;
    uint32_t numBlocks = static_cast<uint32_t>((bin.size() + kPayloadPerBlock - 1) / kPayloadPerBlock);
    if (numBlocks == 0) numBlocks = 1;
    std::vector<uint8_t> uf2(numBlocks * 512, 0);

    auto put32 = [](uint8_t* p, uint32_t v) {
        p[0] = v & 0xFF;
        p[1] = (v >> 8) & 0xFF;
        p[2] = (v >> 16) & 0xFF;
        p[3] = (v >> 24) & 0xFF;
    };

    for (uint32_t b = 0; b < numBlocks; ++b) {
        uint8_t* blk = uf2.data() + b * 512;
        put32(blk + 0, 0x0A324655u);
        put32(blk + 4, 0x9E5D5157u);
        put32(blk + 8, 0x00002000u); // FamilyID present
        put32(blk + 12, baseAddr + b * static_cast<uint32_t>(kPayloadPerBlock));
        put32(blk + 16, static_cast<uint32_t>(kPayloadPerBlock));
        put32(blk + 20, b);
        put32(blk + 24, numBlocks);
        put32(blk + 28, familyId);
        size_t off = b * kPayloadPerBlock;
        size_t avail = (off < bin.size()) ? std::min(kPayloadPerBlock, bin.size() - off) : 0;
        if (avail > 0) std::memcpy(blk + 32, bin.data() + off, avail);
        put32(blk + 508, 0x0AB16F30u);
    }
    return uf2;
}

// -----------------------------------------------------------------------------
// AVR (ATmega328P / ATmega2560) Machine Code Generator
// -----------------------------------------------------------------------------

struct AvrTarget {
    std::string mcu;
    uint32_t fCpu = 16000000u;
    uint16_t ramStart = 0x0100;
    uint16_t ramEnd = 0x08FF;
    size_t vectorCount = 26;
    size_t t0Vec = 14; // TIMER0_COMPA vector index (used for millis())
};

static AvrTarget getAvrTarget(const std::string& mcu) {
    if (mcu == "atmega2560") return {"atmega2560", 16000000u, 0x0200, 0x21FF, 57, 21};
    if (mcu == "atmega32u4") return {"atmega32u4", 16000000u, 0x0100, 0x0AFF, 43, 21};
    return {"atmega328p", 16000000u, 0x0100, 0x08FF, 26};
}

class AvrEmitter {
public:
    explicit AvrEmitter(const AvrTarget& tgt, std::vector<Diagnostic>& diags, const std::string& file)
        : tgt_(tgt), diags_(diags), file_(file) {}

    bool generate(const Program& prog, std::vector<uint8_t>& outBin, size_t& outDataBytes) {
        // Reserve interrupt vector table (2 words per vector for JMP)
        words_.assign(tgt_.vectorCount * 2, 0);
        // Fill unused vectors with JMP 0x0000 (reset)
        for (size_t i = 0; i < tgt_.vectorCount; ++i) {
            words_[i * 2] = 0x940C;
            words_[i * 2 + 1] = 0x0000;
        }

        analyze(prog);
        sinkVar_ = allocVar("__sink");
        sinkLeftVar_ = allocVar("__sinkleft");

        // Start of .text after vector table
        uint16_t resetStart = static_cast<uint16_t>(words_.size());
        words_[0] = 0x940C;
        words_[1] = resetStart;

        // Runtime helpers come first; execution jumps over them to the real reset code.
        size_t startJmp = emitJmp();
        delayMsAddr_ = pc();
        emitDelayMsSubroutine(tgt_.fCpu);
        txAddr_ = pc();
        emitSerialTxSubroutine();
        mulAddr_ = pc();
        emitMulSubroutine();
        divAddr_ = pc();
        emitDivSubroutine();
        shlAddr_ = pc();
        emitShiftSubroutine(true);
        shrAddr_ = pc();
        emitShiftSubroutine(false);
        printAddr_ = pc();
        emitPrintI16Subroutine();
        printNumAddr_ = pc();
        emitPrintNumSubroutine();
        printStrAddr_ = pc();
        emitPrintStrSubroutine();
        if (usesMillis_) {
            millisVar_ = allocVar("__millis");
            uint16_t isrAddr = pc();
            emitMillisIsr();
            words_[tgt_.t0Vec * 2] = 0x940C;
            words_[tgt_.t0Vec * 2 + 1] = isrAddr;
        }
        patchJmp(startJmp, pc());

        // __reset: CLI, init SREG=0, SPH/SPL=RAMEND
        emit(0x94F8); // CLI
        emit(0x2411); // EOR r1, r1 (r1 = 0 convention)
        emit(outw(0x3F, 1)); // OUT SREG, r1
        emit(ldi(16, static_cast<uint8_t>(tgt_.ramEnd & 0xFF)));
        emit(outw(0x3D, 16)); // OUT SPL, r16
        emit(ldi(16, static_cast<uint8_t>((tgt_.ramEnd >> 8) & 0xFF)));
        emit(outw(0x3E, 16)); // OUT SPH, r16
        emit(sts(sinkVar_, 1)); emit(sts(static_cast<uint16_t>(sinkVar_ + 1), 1)); // no sink buffer: print to UART

        if (usesMillis_) {
            // Timer0 CTC at 1 kHz -> TIMER0_COMPA ISR increments the millisecond counter
            uint32_t ocr = tgt_.fCpu / 64u / 1000u;
            ocr = ocr > 0 ? ocr - 1 : 0;
            if (ocr > 255) ocr = 255;
            emit(ldi(16, 0x02)); emit(sts(0x0044, 16));                       // TCCR0A = WGM01
            emit(ldi(16, 0x03)); emit(sts(0x0045, 16));                       // TCCR0B = clk/64
            emit(ldi(16, static_cast<uint8_t>(ocr))); emit(sts(0x0047, 16));  // OCR0A
            emit(ldi(16, 0x02)); emit(sts(0x006E, 16));                       // TIMSK0 = OCIE0A
            emit(ldi(16, 0));
            emit(sts(millisVar_, 16));
            emit(sts(static_cast<uint16_t>(millisVar_ + 1), 16));
        }

        // Initialize globals into SRAM starting at ramStart
        for (const auto& g : prog.globals) emitDeclaration(g, true);
        if (usesMillis_) emit(0x9478); // SEI

        const FuncDecl* setupFn = findFunc(prog, "setup");
        const FuncDecl* loopFn = findFunc(prog, "loop");
        const FuncDecl* mainFn = findFunc(prog, "main");
        if (!setupFn && !loopFn && !mainFn) {
            diags_.push_back({file_, 1, 1, "error", "Undefined reference to setup()/loop() or main()"});
            return false;
        }

        // call setup(); L: call loop(); jmp L
        emit(0x940E);
        size_t setupCallIdx = emitPlaceholder();
        emit(0x940E);
        size_t loopCallIdx = emitPlaceholder();
        emit(0x940C);
        emit(static_cast<uint16_t>(loopCallIdx - 1));

        // User helper functions
        for (const auto& fn : prog.functions) {
            if (fn.name == "setup" || fn.name == "loop") continue;
            funcAddrs_[fn.name] = pc();
            curFn_ = fn.name;
            loops_.clear();
            for (const auto& st : fn.body) emitStmt(st);
            emit(0x9508); // RET
        }

        uint16_t setupAddr = pc();
        funcAddrs_["setup"] = setupAddr;
        curFn_ = "setup";
        loops_.clear();
        if (setupFn) {
            for (const auto& st : setupFn->body) emitStmt(st);
        }
        emit(0x9508); // RET

        uint16_t loopAddr = pc();
        funcAddrs_["loop"] = loopAddr;
        curFn_ = "loop";
        loops_.clear();
        if (loopFn) {
            for (const auto& st : loopFn->body) emitStmt(st);
        }
        emit(0x9508); // RET
        curFn_.clear();

        // Calls to functions that were defined later in the file
        for (const auto& pendingCall : pendingCalls_) {
            auto it = funcAddrs_.find(pendingCall.second);
            if (it == funcAddrs_.end()) {
                diags_.push_back({file_, 1, 1, "error", "Undefined function '" + pendingCall.second + "'"});
            } else {
                words_[pendingCall.first] = it->second;
            }
        }
        words_[setupCallIdx] = setupAddr;
        words_[loopCallIdx] = loopAddr;

        if (nextRamOffset_ + 64 > tgt_.ramEnd) {
            diags_.push_back({file_, 1, 1, "error", "Program uses too much RAM for " + tgt_.mcu});
        }

        outDataBytes = nextRamOffset_ - tgt_.ramStart;
        outBin.reserve(words_.size() * 2 + rodata_.size());
        for (uint16_t w : words_) {
            outBin.push_back(static_cast<uint8_t>(w & 0xFF));
            outBin.push_back(static_cast<uint8_t>((w >> 8) & 0xFF));
        }
        return diags_.empty();
    }

private:
    AvrTarget tgt_;
    std::vector<Diagnostic>& diags_;
    std::string file_;
    std::vector<uint16_t> words_;
    std::vector<uint8_t> rodata_;
    std::map<std::string, uint16_t> vars_;
    std::map<std::string, uint16_t> funcAddrs_;
    uint16_t nextRamOffset_ = tgt_.ramStart;

    struct LoopCtx {
        bool isSwitch = false;
        std::vector<size_t> breaks;
        std::vector<size_t> continues;
    };
    std::vector<LoopCtx> loops_;
    std::string curFn_;
    std::map<std::string, const FuncDecl*> funcDecls_;
    std::map<std::string, long long> constVars_;
    std::vector<std::pair<size_t, std::string>> pendingCalls_;
    uint16_t delayMsAddr_ = 0, txAddr_ = 0, mulAddr_ = 0, divAddr_ = 0, shlAddr_ = 0, shrAddr_ = 0, printAddr_ = 0;
    uint16_t millisVar_ = 0;
    bool usesMillis_ = false;
    // printf support: while sinkVar_ != 0 every printed byte is appended to that buffer instead of going to the UART.
    uint16_t sinkVar_ = 0, sinkLeftVar_ = 0, printNumAddr_ = 0, printStrAddr_ = 0;
    struct ArrInfo { uint16_t addr = 0; int eb = 1; int bytes = 0; };
    std::map<std::string, ArrInfo> arrays_;     // key = (function::)name
    std::set<std::string> charVars_;
    std::map<std::string, int> ptrElem_;        // pointer variables -> element size

    // Absolute JMP/CALL (2 words) so control flow works across the whole flash, not just +-2K words.
    size_t emitJmp() { emit(0x940C); return emitPlaceholder(); }
    void patchJmp(size_t idx, uint16_t target) { words_[idx] = target; }
    size_t emitJmpIfZero() { emit(orw(24, 25)); emit(brne(2)); return emitJmp(); }
    size_t emitJmpIfNonZero() { emit(orw(24, 25)); emit(breq(2)); return emitJmp(); }
    void emitCallTo(uint16_t target) { emit(0x940E); emit(target); }

    static uint16_t movr(int rd, int rr) {
        return static_cast<uint16_t>(0x2C00 | ((rr & 0x10) << 5) | ((rd & 0x1F) << 4) | (rr & 0x0F));
    }
    static uint16_t incr(int rd) { return static_cast<uint16_t>(0x9403 | ((rd & 0x1F) << 4)); }
    static uint16_t decr(int rd) { return static_cast<uint16_t>(0x940A | ((rd & 0x1F) << 4)); }
    static uint16_t lsrr(int rd) { return static_cast<uint16_t>(0x9406 | ((rd & 0x1F) << 4)); }
    static uint16_t rorr(int rd) { return static_cast<uint16_t>(0x9407 | ((rd & 0x1F) << 4)); }
    static uint16_t brcc(int rel) { return static_cast<uint16_t>(0xF400 | ((rel & 0x7F) << 3)); }
    static uint16_t brcs(int rel) { return static_cast<uint16_t>(0xF000 | ((rel & 0x7F) << 3)); }
    static uint16_t brlt(int rel) { return static_cast<uint16_t>(0xF004 | ((rel & 0x7F) << 3)); }
    static uint16_t brge(int rel) { return static_cast<uint16_t>(0xF404 | ((rel & 0x7F) << 3)); }

    void emitMulSubroutine() {
        // r23:r22 * r25:r24 -> r25:r24 (low 16 bits)
        emit(eorw(20, 20)); emit(eorw(21, 21)); emit(ldi(18, 16));
        uint16_t loop = pc();
        emit(lsrr(25)); emit(rorr(24));
        size_t brNc = emitPlaceholder();
        emit(addw(20, 22)); emit(adcw(21, 23));
        uint16_t skip = pc();
        emit(addw(22, 22)); emit(adcw(23, 23));
        emit(decr(18));
        emit(brne(static_cast<int>(loop) - static_cast<int>(pc() + 1)));
        emit(movr(24, 20)); emit(movr(25, 21));
        emit(0x9508);
        words_[brNc] = brcc(static_cast<int>(skip) - static_cast<int>(brNc + 1));
    }

    void emitDivSubroutine() {
        // unsigned r23:r22 / r25:r24 -> quotient r23:r22, remainder r19:r18 (divide by zero gives 0xFFFF)
        emit(eorw(18, 18)); emit(eorw(19, 19)); emit(ldi(17, 16));
        uint16_t loop = pc();
        emit(addw(22, 22)); emit(adcw(23, 23)); emit(adcw(18, 18)); emit(adcw(19, 19));
        emit(cpw(18, 24)); emit(cpcw(19, 25));
        size_t brLo = emitPlaceholder();
        emit(subw(18, 24)); emit(sbcw(19, 25));
        emit(incr(22));
        uint16_t skip = pc();
        emit(decr(17));
        emit(brne(static_cast<int>(loop) - static_cast<int>(pc() + 1)));
        emit(0x9508);
        words_[brLo] = brcs(static_cast<int>(skip) - static_cast<int>(brLo + 1));
    }

    void emitShiftSubroutine(bool left) {
        // r23:r22 shifted by the count in r24 -> r25:r24
        uint16_t loop = pc();
        emit(andw(24, 24));
        size_t brDone = emitPlaceholder();
        if (left) { emit(addw(22, 22)); emit(adcw(23, 23)); }
        else { emit(lsrr(23)); emit(rorr(22)); }
        emit(decr(24));
        emit(rjmp(static_cast<int>(loop) - static_cast<int>(pc() + 1)));
        uint16_t done = pc();
        emit(movr(24, 22)); emit(movr(25, 23));
        emit(0x9508);
        words_[brDone] = breq(static_cast<int>(done) - static_cast<int>(brDone + 1));
    }

    void emitPrintI16Subroutine() {
        // Prints the signed 16-bit value in r25:r24 as decimal text
        emit(sbrs(25, 7));
        size_t rjPos = emitPlaceholder();
        emit(push(24)); emit(push(25));
        emit(ldi(24, '-'));
        emitCallTo(txAddr_);
        emit(pop(25)); emit(pop(24));
        emit(0x9590); emit(0x9580); emit(0x9601); // negate
        uint16_t pos = pc();
        words_[rjPos] = rjmp(static_cast<int>(pos) - static_cast<int>(rjPos + 1));
        emit(ldi(20, 0));
        uint16_t l1 = pc();
        emit(movr(22, 24)); emit(movr(23, 25));
        emit(ldi(24, 10)); emit(ldi(25, 0));
        emitCallTo(divAddr_);
        emit(push(18)); emit(incr(20));
        emit(movr(24, 22)); emit(movr(25, 23));
        emit(movr(16, 24)); emit(orw(16, 25));
        emit(brne(static_cast<int>(l1) - static_cast<int>(pc() + 1)));
        uint16_t l2 = pc();
        emit(pop(24)); emit(ldi(16, '0')); emit(addw(24, 16));
        emitCallTo(txAddr_);
        emit(decr(20));
        emit(brne(static_cast<int>(l2) - static_cast<int>(pc() + 1)));
        emit(0x9508);
    }

    void emitMillisIsr() {
        emit(push(24)); emit(inw(24, 0x3F)); emit(push(24)); emit(push(25));
        emit(lds(24, millisVar_)); emit(lds(25, static_cast<uint16_t>(millisVar_ + 1)));
        emit(0x9601); // ADIW r24, 1
        emit(sts(millisVar_, 24)); emit(sts(static_cast<uint16_t>(millisVar_ + 1), 25));
        emit(pop(25)); emit(pop(24)); emit(outw(0x3F, 24)); emit(pop(24));
        emit(0x9518); // RETI
    }

    uint16_t pc() const { return static_cast<uint16_t>(words_.size()); }
    void emit(uint16_t w) { words_.push_back(w); }
    size_t emitPlaceholder() { words_.push_back(0x0000); return words_.size() - 1; }

    uint16_t allocVar(const std::string& name) {
        auto it = vars_.find(name);
        if (it != vars_.end()) return it->second;
        uint16_t addr = nextRamOffset_;
        vars_[name] = addr;
        nextRamOffset_ += 2;
        return addr;
    }

    static const FuncDecl* findFunc(const Program& p, const std::string& name) {
        for (const auto& f : p.functions) if (f.name == name) return &f;
        return nullptr;
    }

    // AVR instruction helpers
    static uint16_t ldi(int rd, uint8_t k) {
        return static_cast<uint16_t>(0xE000 | ((k & 0xF0) << 4) | (((rd - 16) & 0x0F) << 4) | (k & 0x0F));
    }
    static uint16_t outw(uint8_t io, int rr) {
        return static_cast<uint16_t>(0xB800 | ((io & 0x30) << 5) | ((rr & 0x1F) << 4) | (io & 0x0F));
    }
    static uint16_t inw(int rd, uint8_t io) {
        return static_cast<uint16_t>(0xB000 | ((io & 0x30) << 5) | ((rd & 0x1F) << 4) | (io & 0x0F));
    }
    static uint16_t sbi(uint8_t io, uint8_t bit) {
        return static_cast<uint16_t>(0x9A00 | ((io & 0x1F) << 3) | (bit & 7));
    }
    static uint16_t cbi(uint8_t io, uint8_t bit) {
        return static_cast<uint16_t>(0x9800 | ((io & 0x1F) << 3) | (bit & 7));
    }
    static uint16_t addw(int rd, int rr) {
        return static_cast<uint16_t>(0x0C00 | ((rr & 0x10) << 5) | ((rd & 0x1F) << 4) | (rr & 0x0F));
    }
    static uint16_t adcw(int rd, int rr) {
        return static_cast<uint16_t>(0x1C00 | ((rr & 0x10) << 5) | ((rd & 0x1F) << 4) | (rr & 0x0F));
    }
    static uint16_t subw(int rd, int rr) {
        return static_cast<uint16_t>(0x1800 | ((rr & 0x10) << 5) | ((rd & 0x1F) << 4) | (rr & 0x0F));
    }
    static uint16_t sbcw(int rd, int rr) {
        return static_cast<uint16_t>(0x0800 | ((rr & 0x10) << 5) | ((rd & 0x1F) << 4) | (rr & 0x0F));
    }
    static uint16_t andw(int rd, int rr) {
        return static_cast<uint16_t>(0x2000 | ((rr & 0x10) << 5) | ((rd & 0x1F) << 4) | (rr & 0x0F));
    }
    static uint16_t orw(int rd, int rr) {
        return static_cast<uint16_t>(0x2800 | ((rr & 0x10) << 5) | ((rd & 0x1F) << 4) | (rr & 0x0F));
    }
    static uint16_t eorw(int rd, int rr) {
        return static_cast<uint16_t>(0x2400 | ((rr & 0x10) << 5) | ((rd & 0x1F) << 4) | (rr & 0x0F));
    }
    static uint16_t cpw(int rd, int rr) {
        return static_cast<uint16_t>(0x1400 | ((rr & 0x10) << 5) | ((rd & 0x1F) << 4) | (rr & 0x0F));
    }
    static uint16_t cpcw(int rd, int rr) {
        return static_cast<uint16_t>(0x0400 | ((rr & 0x10) << 5) | ((rd & 0x1F) << 4) | (rr & 0x0F));
    }
    static uint16_t cpi(int rd, uint8_t k) {
        return static_cast<uint16_t>(0x3000 | ((k & 0xF0) << 4) | (((rd - 16) & 0x0F) << 4) | (k & 0x0F));
    }
    static uint16_t sbiw(int rd, uint8_t k) {
        uint8_t d = static_cast<uint8_t>((rd - 24) / 2);
        return static_cast<uint16_t>(0x9700 | ((k & 0x30) << 2) | ((d & 3) << 4) | (k & 0x0F));
    }
    static uint16_t push(int rr) { return static_cast<uint16_t>(0x920F | ((rr & 0x1F) << 4)); }
    static uint16_t pop(int rd) { return static_cast<uint16_t>(0x900F | ((rd & 0x1F) << 4)); }
    static uint16_t rjmp(int rel) { return static_cast<uint16_t>(0xC000 | (rel & 0x0FFF)); }
    static uint16_t rcall(int rel) { return static_cast<uint16_t>(0xD000 | (rel & 0x0FFF)); }
    static uint16_t brne(int rel) { return static_cast<uint16_t>(0xF401 | ((rel & 0x7F) << 3)); }
    static uint16_t breq(int rel) { return static_cast<uint16_t>(0xF001 | ((rel & 0x7F) << 3)); }
    static uint16_t sbrs(int rr, int bit) { return static_cast<uint16_t>(0xFE00 | ((rr & 0x1F) << 4) | (bit & 7)); }
    uint16_t sts(uint16_t addr, int rr) {
        emit(static_cast<uint16_t>(0x9200 | ((rr & 0x1F) << 4)));
        return addr;
    }
    uint16_t lds(int rd, uint16_t addr) {
        emit(static_cast<uint16_t>(0x9000 | ((rd & 0x1F) << 4)));
        return addr;
    }

    static bool mapArduinoPin(int pin, uint8_t& ddrIo, uint8_t& portIo, uint8_t& pinIo, uint8_t& bit) {
        if (pin >= 0 && pin <= 7) { ddrIo = 0x0A; portIo = 0x0B; pinIo = 0x09; bit = static_cast<uint8_t>(pin); return true; }
        if (pin >= 8 && pin <= 13) { ddrIo = 0x04; portIo = 0x05; pinIo = 0x03; bit = static_cast<uint8_t>(pin - 8); return true; }
        if (pin >= 14 && pin <= 19) { ddrIo = 0x07; portIo = 0x08; pinIo = 0x06; bit = static_cast<uint8_t>(pin - 14); return true; }
        return false;
    }

    void emitDelayMsSubroutine(uint32_t fCpu) {
        // Entry: r25:r24 = ms count. Return when 0.
        // Inner loop: ~ (fCpu / 4000) iterations of SBIW r26,1 (2 cyc) + BRNE (2 cyc) = 4 cyc/iter
        uint16_t inner = static_cast<uint16_t>(std::clamp<uint32_t>(fCpu / 4000u, 1u, 65000u));
        size_t outerCheck = pc();
        emit(cpi(24, 0));
        // if r24 != 0 skip r25 check -> inner loop
        size_t br1 = emitPlaceholder();
        emit(cpi(25, 0));
        size_t brDone = emitPlaceholder();
        // __ms_inner:
        uint16_t innerEntry = pc();
        emit(ldi(26, static_cast<uint8_t>(inner & 0xFF)));
        emit(ldi(27, static_cast<uint8_t>((inner >> 8) & 0xFF)));
        emit(sbiw(26, 1));
        emit(brne(-2));
        emit(sbiw(24, 1));
        emit(rjmp(static_cast<int>(outerCheck) - static_cast<int>(pc() + 1)));
        uint16_t retPos = pc();
        emit(0x9508); // RET
        words_[br1] = brne(static_cast<int>(innerEntry) - static_cast<int>(br1 + 1));
        words_[brDone] = breq(static_cast<int>(retPos) - static_cast<int>(brDone + 1));
    }

    void emitSerialInitSubroutine(uint32_t fCpu) {
        // UBRR0 = (fCpu / (16 * 115200)) - 1 -> for 16MHz ~8 (115200) or 103 (9600)
        // r25:r24 passed as ubrr precomputed or use default 103 for 9600 if 0
        uint16_t defaultUbrr = static_cast<uint16_t>((fCpu / (16u * 9600u)) - 1u);
        emit(ldi(16, static_cast<uint8_t>(defaultUbrr & 0xFF)));
        emit(sts(0x00C4, 16)); // UBRR0L
        emit(ldi(16, static_cast<uint8_t>(defaultUbrr >> 8)));
        emit(sts(0x00C5, 16)); // UBRR0H
        emit(ldi(16, 0x18));   // RXEN0 | TXEN0
        emit(sts(0x00C1, 16)); // UCSR0B
        emit(ldi(16, 0x06));   // 8N1
        emit(sts(0x00C2, 16)); // UCSR0C
        emit(0x9508);          // RET
    }

    static uint16_t ldZ(int rd, bool postInc) { return static_cast<uint16_t>((postInc ? 0x9001 : 0x8000) | ((rd & 0x1F) << 4)); }
    static uint16_t stZ(int rr, bool postInc) { return static_cast<uint16_t>((postInc ? 0x9201 : 0x8200) | ((rr & 0x1F) << 4)); }

    void emitSerialTxSubroutine() {
        // r24 = byte to output. If a printf buffer is active (sinkVar_ != 0) the byte is appended to it
        // (silently dropped when full), otherwise it is sent over the UART. Clobbers r16, r30, r31.
        emit(lds(30, sinkVar_)); emit(lds(31, static_cast<uint16_t>(sinkVar_ + 1)));
        emit(movr(16, 30)); emit(orw(16, 31));
        size_t bUart = emitPlaceholder();
        emit(lds(16, sinkLeftVar_));
        emit(andw(16, 16));
        size_t bFull = emitPlaceholder();
        emit(decr(16)); emit(sts(sinkLeftVar_, 16));
        emit(stZ(24, true));
        emit(sts(sinkVar_, 30)); emit(sts(static_cast<uint16_t>(sinkVar_ + 1), 31));
        uint16_t done = pc();
        emit(0x9508);
        uint16_t uart = pc();
        uint16_t waitLoop = pc();
        emit(lds(16, 0x00C0)); // UCSR0A
        emit(sbrs(16, 5));     // UDRE0 (bit 5)
        emit(rjmp(static_cast<int>(waitLoop) - static_cast<int>(pc() + 1)));
        emit(sts(0x00C6, 24)); // UDR0
        emit(0x9508);
        words_[bUart] = breq(static_cast<int>(uart) - static_cast<int>(bUart + 1));
        words_[bFull] = breq(static_cast<int>(done) - static_cast<int>(bFull + 1));
    }

    // Prints the NUL-terminated string at the address in r25:r24.
    void emitPrintStrSubroutine() {
        emit(movr(30, 24)); emit(movr(31, 25));
        uint16_t loop = pc();
        emit(ldZ(24, true));
        emit(andw(24, 24));
        size_t bDone = emitPlaceholder();
        emit(push(30)); emit(push(31));
        emitCallTo(txAddr_);
        emit(pop(31)); emit(pop(30));
        emit(rjmp(static_cast<int>(loop) - static_cast<int>(pc() + 1)));
        uint16_t done = pc();
        emit(0x9508);
        words_[bDone] = breq(static_cast<int>(done) - static_cast<int>(bDone + 1));
    }

    // Prints r25:r24 in base r22 (2..16). r21 flags: bit0 = signed, bit1 = upper-case hex, bit2 = zero padding. r20 = minimum width.
    void emitPrintNumSubroutine() {
        emit(movr(26, 22)); emit(movr(27, 20));   // r26 = base, r27 = width
        emit(eorw(28, 28));                       // r28 = 1 if a '-' must be printed
        emit(sbrs(21, 0));
        size_t jUns1 = emitJmp();                 // not signed -> unsigned path
        emit(sbrs(25, 7));
        size_t jUns2 = emitJmp();                 // not negative -> unsigned path
        emit(ldi(28, 1));
        emit(0x9590); emit(0x9580); emit(0x9601); // negate r25:r24
        uint16_t unsPath = pc();
        patchJmp(jUns1, unsPath); patchJmp(jUns2, unsPath);
        emit(ldi(20, 0));                         // r20 = number of digits
        uint16_t digits = pc();
        emit(movr(22, 24)); emit(movr(23, 25));
        emit(movr(24, 26)); emit(ldi(25, 0));
        emitCallTo(divAddr_);                     // q = r23:r22, rem = r19:r18
        emit(movr(16, 18));
        emit(cpi(16, 10));
        size_t bDec = emitPlaceholder();          // brlo -> decimal digit
        emit(ldi(17, 10)); emit(subw(16, 17));
        emit(ldi(17, 'a'));
        emit(sbrs(21, 1));
        emit(rjmp(1));
        emit(ldi(17, 'A'));
        emit(addw(16, 17));
        size_t jPush = emitPlaceholder();         // rjmp push
        uint16_t decimal = pc();
        emit(ldi(17, '0')); emit(addw(16, 17));
        uint16_t pushDigit = pc();
        emit(push(16)); emit(incr(20));
        emit(movr(24, 22)); emit(movr(25, 23));
        emit(movr(16, 24)); emit(orw(16, 25));
        emit(brne(static_cast<int>(digits) - static_cast<int>(pc() + 1)));
        words_[bDec] = brcs(static_cast<int>(decimal) - static_cast<int>(bDec + 1));
        words_[jPush] = rjmp(static_cast<int>(pushDigit) - static_cast<int>(jPush + 1));
        // pads = width - digits - sign (never negative)
        emit(movr(16, 27)); emit(subw(16, 20)); emit(subw(16, 28));
        emit(movr(29, 16));
        emit(sbrs(29, 7));
        emit(rjmp(1));
        emit(ldi(29, 0));
        emit(sbrs(21, 2));
        size_t jSpaces = emitPlaceholder();       // rjmp spaces (no zero padding)
        // zero padding: sign, zeros, digits
        emit(andw(28, 28));
        size_t bNoSign = emitPlaceholder();
        emit(ldi(24, '-')); emitCallTo(txAddr_);
        uint16_t zpLoop = pc();
        words_[bNoSign] = breq(static_cast<int>(zpLoop) - static_cast<int>(bNoSign + 1));
        emit(andw(29, 29));
        size_t bZDone = emitPlaceholder();
        emit(ldi(24, '0')); emitCallTo(txAddr_);
        emit(decr(29));
        emit(rjmp(static_cast<int>(zpLoop) - static_cast<int>(pc() + 1)));
        size_t jOut1 = emitPlaceholder();
        words_[bZDone] = breq(static_cast<int>(pc()) - static_cast<int>(bZDone + 1));
        // (zero padding falls through to the digit output via jump below)
        size_t jOut2 = emitPlaceholder();
        // space padding: spaces, sign, digits
        uint16_t spaces = pc();
        words_[jSpaces] = rjmp(static_cast<int>(spaces) - static_cast<int>(jSpaces + 1));
        uint16_t spLoop = pc();
        emit(andw(29, 29));
        size_t bSpDone = emitPlaceholder();
        emit(ldi(24, ' ')); emitCallTo(txAddr_);
        emit(decr(29));
        emit(rjmp(static_cast<int>(spLoop) - static_cast<int>(pc() + 1)));
        words_[bSpDone] = breq(static_cast<int>(pc()) - static_cast<int>(bSpDone + 1));
        emit(andw(28, 28));
        size_t bNoSign2 = emitPlaceholder();
        emit(ldi(24, '-')); emitCallTo(txAddr_);
        words_[bNoSign2] = breq(static_cast<int>(pc()) - static_cast<int>(bNoSign2 + 1));
        uint16_t out = pc();
        words_[jOut1] = rjmp(static_cast<int>(out) - static_cast<int>(jOut1 + 1));
        words_[jOut2] = rjmp(static_cast<int>(out) - static_cast<int>(jOut2 + 1));
        uint16_t outLoop = pc();
        emit(pop(24));
        emitCallTo(txAddr_);
        emit(decr(20));
        emit(brne(static_cast<int>(outLoop) - static_cast<int>(pc() + 1)));
        emit(0x9508);
    }

    void emitSerialPrintlnSubroutine(uint16_t txAddr) {
        // Sends r24 byte + '\r' + '\n'
        emit(rcall(static_cast<int>(txAddr) - static_cast<int>(pc() + 1)));
        emit(ldi(24, '\r'));
        emit(rcall(static_cast<int>(txAddr) - static_cast<int>(pc() + 1)));
        emit(ldi(24, '\n'));
        emit(rcall(static_cast<int>(txAddr) - static_cast<int>(pc() + 1)));
        emit(0x9508);
    }

    void emitLoadConst16(int regLo, int regHi, uint16_t val) {
        emit(ldi(regLo, static_cast<uint8_t>(val & 0xFF)));
        emit(ldi(regHi, static_cast<uint8_t>((val >> 8) & 0xFF)));
    }

    // ---------------------------------------------------------------------
    // Program analysis (const globals, millis() usage, function table)
    // ---------------------------------------------------------------------
    static void walkExpr(const Expr& e, const std::function<void(const Expr&)>& fn) {
        fn(e);
        for (const auto& a : e.args) walkExpr(a, fn);
        for (const auto& c : e.children) walkExpr(c, fn);
    }
    static void walkStmt(const Stmt& s, const std::function<void(const Stmt&)>& sfn,
                         const std::function<void(const Expr&)>& efn) {
        sfn(s);
        walkExpr(s.expr, efn);
        walkExpr(s.index, efn);
        for (const auto& ie : s.initList) walkExpr(ie, efn);
        for (const auto& c : s.body) walkStmt(c, sfn, efn);
        for (const auto& c : s.elseBody) walkStmt(c, sfn, efn);
        if (s.initStmt) walkStmt(*s.initStmt, sfn, efn);
        if (s.stepStmt) walkStmt(*s.stepStmt, sfn, efn);
    }

    void analyze(const Program& prog) {
        std::set<std::string> assigned;
        auto noteExpr = [&](const Expr& x) {
            if (x.kind == Expr::Kind::Call && x.name == "millis") usesMillis_ = true;
        };
        auto noteStmt = [&](const Stmt& x) {
            if (x.kind == Stmt::Kind::Assign) assigned.insert(x.varName);
        };
        for (const auto& f : prog.functions) {
            funcDecls_[f.name] = &f;
            for (size_t pi = 0; pi < f.params.size(); ++pi) {
                allocVar(f.name + "::" + f.params[pi]);
                if (pi < f.paramPtr.size() && f.paramPtr[pi] > 0) ptrElem_[f.name + "::" + f.params[pi]] = f.paramPtr[pi];
            }
            for (const auto& st : f.body) walkStmt(st, noteStmt, noteExpr);
        }
        for (const auto& g : prog.globals) walkExpr(g.expr, noteExpr);
        for (const auto& g : prog.globals) {
            long long v = 0;
            if (!g.isArray && !g.isPtr && !assigned.count(g.varName) && constValue(g.expr, v)) constVars_[g.varName] = v;
        }
    }

    bool constValue(const Expr& e, long long& out) const {
        switch (e.kind) {
            case Expr::Kind::Num: out = e.numVal; return true;
            case Expr::Kind::Var: {
                if (e.name == "LED_BUILTIN") { out = 13; return true; }
                if (curFn_.empty() || !vars_.count(curFn_ + "::" + e.name)) {
                    auto it = constVars_.find(e.name);
                    if (it != constVars_.end()) { out = it->second; return true; }
                }
                return false;
            }
            case Expr::Kind::Unary: {
                long long v = 0;
                if (!constValue(e.children[0], v)) return false;
                if (e.op == "-") out = -v;
                else if (e.op == "~") out = ~v;
                else if (e.op == "!") out = !v;
                else return false;
                return true;
            }
            case Expr::Kind::Binary: {
                long long a = 0, b = 0;
                if (!constValue(e.children[0], a) || !constValue(e.children[1], b)) return false;
                if (e.op == "+") out = a + b;
                else if (e.op == "-") out = a - b;
                else if (e.op == "*") out = a * b;
                else if (e.op == "/" && b != 0) out = a / b;
                else if (e.op == "%" && b != 0) out = a % b;
                else if (e.op == "&") out = a & b;
                else if (e.op == "|") out = a | b;
                else if (e.op == "^") out = a ^ b;
                else if (e.op == "<<") out = a << (b & 31);
                else if (e.op == ">>") out = a >> (b & 31);
                else return false;
                return true;
            }
            default: return false;
        }
    }

    bool findVar(const std::string& name, uint16_t& addr) const {
        if (!curFn_.empty()) {
            auto it = vars_.find(curFn_ + "::" + name);
            if (it != vars_.end()) { addr = it->second; return true; }
        }
        auto it = vars_.find(name);
        if (it != vars_.end()) { addr = it->second; return true; }
        return false;
    }
    uint16_t declareLocal(const std::string& name) {
        return allocVar(curFn_.empty() ? name : curFn_ + "::" + name);
    }

    std::string scopedName(const std::string& name) const { return curFn_.empty() ? name : curFn_ + "::" + name; }

    const ArrInfo* findArray(const std::string& name) const {
        if (!curFn_.empty()) {
            auto it = arrays_.find(curFn_ + "::" + name);
            if (it != arrays_.end()) return &it->second;
        }
        auto it = arrays_.find(name);
        return it != arrays_.end() ? &it->second : nullptr;
    }
    int ptrElemOf(const std::string& name) const {
        if (!curFn_.empty()) {
            auto it = ptrElem_.find(curFn_ + "::" + name);
            if (it != ptrElem_.end()) return it->second;
        }
        auto it = ptrElem_.find(name);
        return it != ptrElem_.end() ? it->second : 0;
    }
    // true when `name` holds text: a char array or a char pointer
    bool isTextVar(const std::string& name) const {
        if (const ArrInfo* a = findArray(name)) return a->eb == 1;
        return ptrElemOf(name) == 1;
    }

    void emitStoreConstRam(uint16_t addr, uint8_t value) {
        emit(ldi(24, value));
        emit(sts(addr, 24));
    }

    void emitZeroRam(uint16_t addr, int n) {
        while (n > 0) {
            int c = std::min(n, 255);
            emit(ldi(30, static_cast<uint8_t>(addr & 0xFF))); emit(ldi(31, static_cast<uint8_t>(addr >> 8)));
            emit(ldi(24, static_cast<uint8_t>(c)));
            uint16_t loop = pc();
            emit(stZ(1, true));
            emit(decr(24));
            emit(brne(static_cast<int>(loop) - static_cast<int>(pc() + 1)));
            addr = static_cast<uint16_t>(addr + c);
            n -= c;
        }
    }

    // Declares a scalar, array or pointer (global when `isGlobal`, otherwise local to the current function).
    void emitDeclaration(const Stmt& s, bool isGlobal) {
        const std::string key = isGlobal ? s.varName : scopedName(s.varName);
        const int eb = s.elemBytes;
        if (s.isArray) {
            long long n = 0;
            const bool isStr = s.initList.empty() && s.expr.kind == Expr::Kind::StringLit && eb == 1;
            if (s.hasSize) {
                if (!constValue(s.index, n) || n <= 0) {
                    diags_.push_back({file_, s.line, s.col, "error", "Size of array '" + s.varName + "' must be a positive compile-time constant"});
                    return;
                }
            } else {
                n = isStr ? static_cast<long long>(s.expr.name.size()) + 1 : static_cast<long long>(s.initList.size());
                if (n <= 0) {
                    diags_.push_back({file_, s.line, s.col, "error", "Array '" + s.varName + "' needs a size or an initializer"});
                    return;
                }
            }
            if (n * eb > 1024) {
                diags_.push_back({file_, s.line, s.col, "error", "Array '" + s.varName + "' is too large for the built-in AVR compiler (max 1024 bytes)"});
                return;
            }
            ArrInfo info;
            info.addr = nextRamOffset_; info.eb = eb; info.bytes = static_cast<int>(n * eb);
            nextRamOffset_ = static_cast<uint16_t>(nextRamOffset_ + n * eb);
            arrays_[key] = info;
            const bool hasInit = isStr || !s.initList.empty();
            if (isGlobal || hasInit) emitZeroRam(info.addr, static_cast<int>(n * eb));
            if (isStr) {
                for (size_t i = 0; i < s.expr.name.size() && static_cast<long long>(i) < n; ++i)
                    emitStoreConstRam(static_cast<uint16_t>(info.addr + i), static_cast<uint8_t>(s.expr.name[i]));
            }
            for (size_t i = 0; i < s.initList.size() && static_cast<long long>(i) < n; ++i) {
                emitExpr(s.initList[i]);
                emit(sts(static_cast<uint16_t>(info.addr + i * eb), 24));
                if (eb == 2) emit(sts(static_cast<uint16_t>(info.addr + i * eb + 1), 25));
            }
            return;
        }
        uint16_t addr = isGlobal ? allocVar(s.varName) : declareLocal(s.varName);
        if (s.isChar) charVars_.insert(key);
        if (s.isPtr) {
            ptrElem_[key] = eb;
            if (s.expr.kind == Expr::Kind::StringLit) {
                // const char* p = "text";  -> the text is copied to RAM and p points at the copy
                ArrInfo info;
                info.addr = nextRamOffset_; info.eb = 1;
                nextRamOffset_ = static_cast<uint16_t>(nextRamOffset_ + s.expr.name.size() + 1);
                arrays_[key + "$text"] = info;
                for (size_t i = 0; i < s.expr.name.size(); ++i)
                    emitStoreConstRam(static_cast<uint16_t>(info.addr + i), static_cast<uint8_t>(s.expr.name[i]));
                emit(sts(static_cast<uint16_t>(info.addr + s.expr.name.size()), 1));
                emitLoadConst16(24, 25, info.addr);
                emit(sts(addr, 24));
                emit(sts(static_cast<uint16_t>(addr + 1), 25));
                return;
            }
        }
        emitExpr(s.expr);
        emit(sts(addr, 24));
        emit(sts(static_cast<uint16_t>(addr + 1), 25));
    }

    // Leaves the address of name[index] in Z (r31:r30); returns the element size.
    int emitIndexAddress(const std::string& name, const Expr& idx) {
        const ArrInfo* arr = findArray(name);
        int eb = 1;
        uint16_t varAddr = 0;
        bool viaPointer = false;
        if (arr) {
            eb = arr->eb;
        } else if (findVar(name, varAddr)) {
            eb = ptrElemOf(name);
            if (eb == 0) eb = 1;
            viaPointer = true;
        } else {
            diags_.push_back({file_, 1, 1, "error", "'" + name + "' was not declared in this scope"});
            return 1;
        }
        emitExpr(idx);
        if (eb == 2) { emit(0x0F88); emit(0x1F99); } // r25:r24 *= 2
        if (viaPointer) {
            emit(lds(20, varAddr)); emit(lds(21, static_cast<uint16_t>(varAddr + 1)));
        } else {
            emit(ldi(20, static_cast<uint8_t>(arr->addr & 0xFF))); emit(ldi(21, static_cast<uint8_t>(arr->addr >> 8)));
        }
        emit(addw(24, 20)); emit(adcw(25, 21));
        emit(movr(30, 24)); emit(movr(31, 25));
        return eb;
    }

    // ---------------------------------------------------------------------
    // Expressions: result is a 16-bit value in r25:r24
    // ---------------------------------------------------------------------
    void emitNormalizeBool() {
        emit(orw(24, 25));
        emit(ldi(24, 0));
        emit(ldi(25, 0));
        emit(breq(1));
        emit(ldi(24, 1));
    }

    void emitExpr(const Expr& e) {
        switch (e.kind) {
            case Expr::Kind::Num:
                emitLoadConst16(24, 25, static_cast<uint16_t>(e.numVal & 0xFFFF));
                break;
            case Expr::Kind::StringLit:
                emitLoadConst16(24, 25, static_cast<uint16_t>(e.name.empty() ? 0 : static_cast<unsigned char>(e.name[0])));
                break;
            case Expr::Kind::Var: {
                if (e.name == "LED_BUILTIN") {
                    emitLoadConst16(24, 25, 13);
                    break;
                }
                if (e.name == "HEX") { emitLoadConst16(24, 25, 16); break; }
                if (e.name == "DEC") { emitLoadConst16(24, 25, 10); break; }
                if (e.name == "OCT") { emitLoadConst16(24, 25, 8); break; }
                if (e.name == "BIN") { emitLoadConst16(24, 25, 2); break; }
                if (const ArrInfo* arr = findArray(e.name)) { // an array used as a value is its address
                    emitLoadConst16(24, 25, arr->addr);
                    break;
                }
                uint16_t addr = 0;
                if (!findVar(e.name, addr)) {
                    diags_.push_back({file_, 1, 1, "error", "'" + e.name + "' was not declared in this scope"});
                    emitLoadConst16(24, 25, 0);
                } else {
                    emit(lds(24, addr));
                    emit(lds(25, static_cast<uint16_t>(addr + 1)));
                }
                break;
            }
            case Expr::Kind::Unary: {
                emitExpr(e.children[0]);
                if (e.op == "-") {
                    emit(0x9590); // COM r25
                    emit(0x9580); // COM r24
                    emit(0x9601); // ADIW r24, 1
                } else if (e.op == "~") {
                    emit(0x9580);
                    emit(0x9590);
                } else if (e.op == "!") {
                    emit(orw(24, 25));
                    emit(ldi(25, 0));
                    size_t brZ = emitPlaceholder();
                    emit(ldi(24, 0));
                    size_t rjEnd = emitPlaceholder();
                    uint16_t setOne = pc();
                    emit(ldi(24, 1));
                    uint16_t end = pc();
                    words_[brZ] = breq(static_cast<int>(setOne) - static_cast<int>(brZ + 1));
                    words_[rjEnd] = rjmp(static_cast<int>(end) - static_cast<int>(rjEnd + 1));
                }
                break;
            }
            case Expr::Kind::Ternary: {
                emitExpr(e.children[0]);
                size_t jz = emitJmpIfZero();
                emitExpr(e.children[1]);
                size_t jEnd = emitJmp();
                patchJmp(jz, pc());
                emitExpr(e.children[2]);
                patchJmp(jEnd, pc());
                break;
            }
            case Expr::Kind::Index: {
                int eb = emitIndexAddress(e.name, e.children[0]);
                if (eb == 2) { emit(ldZ(24, true)); emit(ldZ(25, false)); }
                else { emit(ldZ(24, false)); emit(eorw(25, 25)); }
                break;
            }
            case Expr::Kind::Binary: {
                if (e.op == "&&" || e.op == "||") {
                    emitExpr(e.children[0]);
                    size_t j1 = (e.op == "&&") ? emitJmpIfZero() : emitJmpIfNonZero();
                    emitExpr(e.children[1]);
                    emitNormalizeBool();
                    size_t j2 = emitJmp();
                    patchJmp(j1, pc());
                    emitLoadConst16(24, 25, e.op == "&&" ? 0 : 1);
                    patchJmp(j2, pc());
                    break;
                }
                emitExpr(e.children[0]);
                emit(push(24));
                emit(push(25));
                emitExpr(e.children[1]);
                // r25:r24 = rhs, r23:r22 = lhs
                emit(pop(23));
                emit(pop(22));
                if (e.op == "+") {
                    emit(addw(22, 24)); emit(adcw(23, 25));
                    emit(movr(24, 22)); emit(movr(25, 23));
                } else if (e.op == "-") {
                    emit(subw(22, 24)); emit(sbcw(23, 25));
                    emit(movr(24, 22)); emit(movr(25, 23));
                } else if (e.op == "&") {
                    emit(andw(24, 22)); emit(andw(25, 23));
                } else if (e.op == "|") {
                    emit(orw(24, 22)); emit(orw(25, 23));
                } else if (e.op == "^") {
                    emit(eorw(24, 22)); emit(eorw(25, 23));
                } else if (e.op == "*") {
                    emitCallTo(mulAddr_);
                } else if (e.op == "/") {
                    emitCallTo(divAddr_);
                    emit(movr(24, 22)); emit(movr(25, 23));
                } else if (e.op == "%") {
                    emitCallTo(divAddr_);
                    emit(movr(24, 18)); emit(movr(25, 19));
                } else if (e.op == "<<") {
                    emitCallTo(shlAddr_);
                } else if (e.op == ">>") {
                    emitCallTo(shrAddr_);
                } else if (e.op == "==" || e.op == "!=" || e.op == "<" || e.op == ">" || e.op == "<=" || e.op == ">=") {
                    bool swap = (e.op == ">" || e.op == "<=");
                    if (!swap) { emit(cpw(22, 24)); emit(cpcw(23, 25)); }
                    else       { emit(cpw(24, 22)); emit(cpcw(25, 23)); }
                    size_t brTrue = emitPlaceholder();
                    emitLoadConst16(24, 25, 0);
                    size_t rjEnd = emitPlaceholder();
                    uint16_t tPos = pc();
                    emitLoadConst16(24, 25, 1);
                    uint16_t ePos = pc();
                    int rel = static_cast<int>(tPos) - static_cast<int>(brTrue + 1);
                    if (e.op == "==") words_[brTrue] = breq(rel);
                    else if (e.op == "!=") words_[brTrue] = brne(rel);
                    else if (e.op == "<" || e.op == ">") words_[brTrue] = brlt(rel);
                    else words_[brTrue] = brge(rel);
                    words_[rjEnd] = rjmp(static_cast<int>(ePos) - static_cast<int>(rjEnd + 1));
                } else {
                    diags_.push_back({file_, 1, 1, "error", "Operator '" + e.op + "' is not supported by the built-in AVR compiler"});
                }
                break;
            }
            case Expr::Kind::Call:
                emitCall(e);
                break;
        }
    }

    // ---------------------------------------------------------------------
    // Serial printing helpers
    // ---------------------------------------------------------------------
    // Resolves HEX/DEC/OCT/BIN or a numeric literal to a base; 0 when it is not a compile-time base.
    int baseOf(const Expr& b) const {
        if (b.kind == Expr::Kind::Num) return (b.numVal >= 2 && b.numVal <= 16) ? static_cast<int>(b.numVal) : 0;
        if (b.kind == Expr::Kind::Var) {
            if (b.name == "HEX") return 16;
            if (b.name == "DEC") return 10;
            if (b.name == "OCT") return 8;
            if (b.name == "BIN") return 2;
        }
        return 0;
    }

    bool isCharVar(const std::string& n) const {
        return (!curFn_.empty() && charVars_.count(curFn_ + "::" + n)) || charVars_.count(n);
    }

    bool isTextExpr(const Expr& a) const {
        if (a.kind == Expr::Kind::StringLit) return true;
        if (a.kind == Expr::Kind::Call && (a.name == "F" || a.name == "PSTR") && a.args.size() == 1) return true;
        if (a.kind == Expr::Kind::Var) return isTextVar(a.name);
        return false;
    }

    void emitPrintText(const Expr& a) {
        if (a.kind == Expr::Kind::Call && a.args.size() == 1) { emitPrintText(a.args[0]); return; }
        if (a.kind == Expr::Kind::StringLit) { emitPrintArg(a, true); return; }
        emitExpr(a);
        emitCallTo(printStrAddr_);
    }

    void emitPrintNumber(const Expr& v, int base, bool isSigned, bool upper, bool zeroPad, int width) {
        emitExpr(v);
        emit(ldi(22, static_cast<uint8_t>(base)));
        emit(ldi(21, static_cast<uint8_t>((isSigned ? 1 : 0) | (upper ? 2 : 0) | (zeroPad ? 4 : 0))));
        emit(ldi(20, static_cast<uint8_t>(width)));
        emitCallTo(printNumAddr_);
    }

    // printf-style formatting to whatever the current sink is (UART unless a buffer is active).
    void emitFormat(const std::string& fmt, const std::vector<Expr>& args, size_t first) {
        size_t ai = first;
        for (size_t i = 0; i < fmt.size(); ++i) {
            unsigned char ch = static_cast<unsigned char>(fmt[i]);
            if (ch != '%') { emit(ldi(24, ch)); emitCallTo(txAddr_); continue; }
            ++i;
            bool zero = false; int width = 0;
            while (i < fmt.size() && (fmt[i] == '0' || fmt[i] == '-' || fmt[i] == '+' || fmt[i] == ' ')) { if (fmt[i] == '0') zero = true; ++i; }
            while (i < fmt.size() && isdigit(static_cast<unsigned char>(fmt[i]))) { width = width * 10 + (fmt[i] - '0'); ++i; }
            while (i < fmt.size() && (fmt[i] == 'l' || fmt[i] == 'h' || fmt[i] == 'z')) ++i;
            if (i >= fmt.size()) break;
            char spec = fmt[i];
            if (spec == '%') { emit(ldi(24, '%')); emitCallTo(txAddr_); continue; }
            if (ai >= args.size()) {
                diags_.push_back({file_, 1, 1, "error", std::string("Too few arguments for format '%") + spec + "'"});
                return;
            }
            const Expr& a = args[ai++];
            switch (spec) {
                case 'd': case 'i': emitPrintNumber(a, 10, true, false, zero, width); break;
                case 'u': emitPrintNumber(a, 10, false, false, zero, width); break;
                case 'x': emitPrintNumber(a, 16, false, false, zero, width); break;
                case 'X': emitPrintNumber(a, 16, false, true, zero, width); break;
                case 'o': emitPrintNumber(a, 8, false, false, zero, width); break;
                case 'b': emitPrintNumber(a, 2, false, false, zero, width); break;
                case 'c': emitExpr(a); emitCallTo(txAddr_); break;
                case 's': emitPrintText(a); break;
                default:
                    diags_.push_back({file_, 1, 1, "error", std::string("printf format '%") + spec + "' is not supported by the built-in AVR compiler (no floating point; use %d %u %x %c %s)"});
                    return;
            }
        }
    }

    void emitPrintArg(const Expr& a, bool raw) {
        if (a.kind == Expr::Kind::Call && (a.name == "F" || a.name == "PSTR") && a.args.size() == 1) {
            emitPrintArg(a.args[0], raw);
            return;
        }
        if (!raw && a.kind == Expr::Kind::Var && isTextVar(a.name)) {
            emitPrintText(a);
            return;
        }
        if (!raw && a.kind == Expr::Kind::Var && isCharVar(a.name)) {
            emitExpr(a);
            emitCallTo(txAddr_);
            return;
        }
        if (a.kind == Expr::Kind::StringLit) {
            for (unsigned char ch : a.name) {
                emit(ldi(24, ch));
                emitCallTo(txAddr_);
            }
        } else if (a.kind == Expr::Kind::Ternary) {
            emitExpr(a.children[0]);
            size_t jz = emitJmpIfZero();
            emitPrintArg(a.children[1], raw);
            size_t jEnd = emitJmp();
            patchJmp(jz, pc());
            emitPrintArg(a.children[2], raw);
            patchJmp(jEnd, pc());
        } else if (a.kind == Expr::Kind::Num && a.name == "char") {
            emit(ldi(24, static_cast<uint8_t>(a.numVal)));
            emitCallTo(txAddr_);
        } else {
            emitExpr(a);
            emitCallTo(raw ? txAddr_ : printAddr_);
        }
    }

    void emitCrlf() {
        emit(ldi(24, '\r')); emitCallTo(txAddr_);
        emit(ldi(24, '\n')); emitCallTo(txAddr_);
    }

    void emitCall(const Expr& e) {
        if (e.name == "pinMode" && e.args.size() == 2) {
            int pin = evalConstPin(e.args[0]);
            uint8_t ddr = 0, port = 0, pinReg = 0, bit = 0;
            if (pin >= 0 && mapArduinoPin(pin, ddr, port, pinReg, bit)) {
                if (e.args[1].kind != Expr::Kind::Num) {
                    diags_.push_back({file_, 1, 1, "error", "pinMode() mode must be INPUT, OUTPUT or INPUT_PULLUP"});
                } else if (e.args[1].numVal == 1) {
                    emit(sbi(ddr, bit));
                } else {
                    emit(cbi(ddr, bit));
                    if (e.args[1].numVal == 2) emit(sbi(port, bit));
                }
            } else if (pin >= 0) {
                diags_.push_back({file_, 1, 1, "error", "Pin " + std::to_string(pin) + " is not available on " + tgt_.mcu});
            }
            return;
        }
        if (e.name == "digitalWrite" && e.args.size() == 2) {
            int pin = evalConstPin(e.args[0]);
            uint8_t ddr = 0, port = 0, pinReg = 0, bit = 0;
            if (pin >= 0 && mapArduinoPin(pin, ddr, port, pinReg, bit)) {
                if (e.args[1].kind == Expr::Kind::Num) {
                    emit(e.args[1].numVal != 0 ? sbi(port, bit) : cbi(port, bit));
                } else {
                    emitExpr(e.args[1]);
                    size_t jz = emitJmpIfZero();
                    emit(sbi(port, bit));
                    size_t jEnd = emitJmp();
                    patchJmp(jz, pc());
                    emit(cbi(port, bit));
                    patchJmp(jEnd, pc());
                }
            } else if (pin >= 0) {
                diags_.push_back({file_, 1, 1, "error", "Pin " + std::to_string(pin) + " is not available on " + tgt_.mcu});
            }
            return;
        }
        if (e.name == "digitalRead" && e.args.size() == 1) {
            int pin = evalConstPin(e.args[0]);
            uint8_t ddr = 0, port = 0, pinReg = 0, bit = 0;
            emitLoadConst16(24, 25, 0);
            if (pin >= 0 && mapArduinoPin(pin, ddr, port, pinReg, bit)) {
                emit(inw(16, pinReg));
                emit(sbrs(16, bit));
                emit(rjmp(1));
                emit(ldi(24, 1));
            }
            return;
        }
        if (e.name == "delay" && e.args.size() == 1) {
            emitExpr(e.args[0]);
            emitCallTo(delayMsAddr_);
            return;
        }
        if (e.name == "delayMicroseconds" && e.args.size() == 1) {
            emit(0x0000); emit(0x0000);
            return;
        }
        if ((e.name == "min" || e.name == "max") && e.args.size() == 2) {
            Expr cmp{Expr::Kind::Binary, 0, "", e.name == "min" ? "<" : ">", {}, {e.args[0], e.args[1]}};
            Expr t;
            t.kind = Expr::Kind::Ternary;
            t.children = {cmp, e.args[0], e.args[1]};
            emitExpr(t);
            return;
        }
        if (e.name == "abs" && e.args.size() == 1) {
            Expr zero{Expr::Kind::Num, 0, "", "", {}, {}};
            Expr cmp{Expr::Kind::Binary, 0, "", "<", {}, {e.args[0], zero}};
            Expr neg{Expr::Kind::Unary, 0, "", "-", {}, {e.args[0]}};
            Expr t;
            t.kind = Expr::Kind::Ternary;
            t.children = {cmp, neg, e.args[0]};
            emitExpr(t);
            return;
        }
        if (e.name == "constrain" && e.args.size() == 3) {
            Expr lt{Expr::Kind::Binary, 0, "", "<", {}, {e.args[0], e.args[1]}};
            Expr gt{Expr::Kind::Binary, 0, "", ">", {}, {e.args[0], e.args[2]}};
            Expr inner;
            inner.kind = Expr::Kind::Ternary;
            inner.children = {gt, e.args[2], e.args[0]};
            Expr t;
            t.kind = Expr::Kind::Ternary;
            t.children = {lt, e.args[1], inner};
            emitExpr(t);
            return;
        }
        if (e.name == "millis" && e.args.empty()) {
            emit(0x94F8); // CLI
            emit(lds(24, millisVar_));
            emit(lds(25, static_cast<uint16_t>(millisVar_ + 1)));
            emit(0x9478); // SEI
            return;
        }
        if (e.name == "Serial.begin") {
            long long baud = 9600;
            if (!e.args.empty() && e.args[0].kind == Expr::Kind::Num && e.args[0].numVal > 0) baud = e.args[0].numVal;
            uint32_t b = static_cast<uint32_t>(baud);
            uint32_t ubrr = (tgt_.fCpu + 4u * b) / (8u * b);
            ubrr = ubrr > 0 ? ubrr - 1 : 0;
            emit(ldi(16, static_cast<uint8_t>(ubrr & 0xFF))); emit(sts(0x00C4, 16)); // UBRR0L
            emit(ldi(16, static_cast<uint8_t>((ubrr >> 8) & 0x0F))); emit(sts(0x00C5, 16)); // UBRR0H
            emit(ldi(16, 0x02)); emit(sts(0x00C0, 16)); // U2X0
            emit(ldi(16, 0x18)); emit(sts(0x00C1, 16)); // RXEN0 | TXEN0
            emit(ldi(16, 0x06)); emit(sts(0x00C2, 16)); // 8N1
            return;
        }
        if (e.name == "Serial.print" || e.name == "Serial.println" || e.name == "Serial.write") {
            bool raw = (e.name == "Serial.write");
            bool ln = (e.name == "Serial.println");
            if (e.args.size() == 2 && !raw) {
                int base = baseOf(e.args[1]);
                if (base == 0) {
                    diags_.push_back({file_, 1, 1, "error", e.name + "(value, base) needs HEX, DEC, OCT, BIN or a constant base"});
                    return;
                }
                emitPrintNumber(e.args[0], base, base == 10, true, false, 0);
                if (ln) emitCrlf();
                return;
            }
            if (e.args.size() > 1) {
                diags_.push_back({file_, 1, 1, "error", e.name + " with these arguments is not supported by the built-in AVR compiler"});
                return;
            }
            if (e.args.empty()) {
                if (ln) emitCrlf();
                return;
            }
            emitPrintArg(e.args[0], raw);
            if (ln) emitCrlf();
            return;
        }

        if (e.name == "sizeof" && e.args.size() == 1) {
            int v = 2;
            if (e.args[0].kind == Expr::Kind::Var) {
                const std::string& n = e.args[0].name;
                if (const ArrInfo* a = findArray(n)) v = a->bytes;
                else if (n == "char" || n == "byte" || n == "uint8_t" || n == "int8_t" || n == "bool") v = 1;
                else if (n == "long" || n == "uint32_t" || n == "int32_t" || n == "float") v = 4;
            }
            emitLoadConst16(24, 25, static_cast<uint16_t>(v));
            return;
        }
        if ((e.name == "F" || e.name == "PSTR") && e.args.size() == 1) {
            emitExpr(e.args[0]);
            return;
        }
        if (e.name == "strlen" && e.args.size() == 1) {
            emitExpr(e.args[0]);
            emit(movr(30, 24)); emit(movr(31, 25));
            emit(ldi(24, 0)); emit(ldi(25, 0));
            uint16_t loop = pc();
            emit(ldZ(16, true));
            emit(andw(16, 16));
            size_t bDone = emitPlaceholder();
            emit(0x9601); // adiw r24,1
            emit(rjmp(static_cast<int>(loop) - static_cast<int>(pc() + 1)));
            words_[bDone] = breq(static_cast<int>(pc()) - static_cast<int>(bDone + 1));
            return;
        }
        if ((e.name == "printf" || e.name == "Serial.printf") && !e.args.empty()) {
            if (e.args[0].kind != Expr::Kind::StringLit) {
                diags_.push_back({file_, 1, 1, "error", e.name + " needs a string literal format"});
                return;
            }
            emitFormat(e.args[0].name, e.args, 1);
            return;
        }
        if ((e.name == "snprintf" && e.args.size() >= 3) || (e.name == "sprintf" && e.args.size() >= 2)) {
            const bool sized = e.name == "snprintf";
            const Expr& fmtE = e.args[sized ? 2 : 1];
            if (fmtE.kind != Expr::Kind::StringLit) {
                diags_.push_back({file_, 1, 1, "error", e.name + " needs a string literal format"});
                return;
            }
            if (sized) {
                emitExpr(e.args[1]);
                emit(andw(25, 25)); emit(breq(1)); emit(ldi(24, 255)); // clamp large sizes to 255
                emit(andw(24, 24)); emit(breq(1)); emit(decr(24));      // room for the terminating NUL
                emit(sts(sinkLeftVar_, 24));
            } else {
                emitStoreConstRam(sinkLeftVar_, 255);
            }
            emitExpr(e.args[0]);
            emit(sts(sinkVar_, 24)); emit(sts(static_cast<uint16_t>(sinkVar_ + 1), 25));
            emitFormat(fmtE.name, e.args, sized ? 3 : 2);
            emit(lds(30, sinkVar_)); emit(lds(31, static_cast<uint16_t>(sinkVar_ + 1)));
            emit(stZ(1, false));                                         // NUL terminator
            emit(sts(sinkVar_, 1)); emit(sts(static_cast<uint16_t>(sinkVar_ + 1), 1));
            emitLoadConst16(24, 25, 0);
            return;
        }

        auto fdIt = funcDecls_.find(e.name);
        if (fdIt != funcDecls_.end()) {
            const FuncDecl& fd = *fdIt->second;
            if (e.args.size() != fd.params.size()) {
                diags_.push_back({file_, 1, 1, "error", "Wrong number of arguments in call to '" + e.name + "'"});
                return;
            }
            for (size_t i = 0; i < e.args.size(); ++i) {
                emitExpr(e.args[i]);
                uint16_t a = allocVar(fd.name + "::" + fd.params[i]);
                emit(sts(a, 24));
                emit(sts(static_cast<uint16_t>(a + 1), 25));
            }
            auto fit = funcAddrs_.find(e.name);
            if (fit != funcAddrs_.end()) {
                emitCallTo(fit->second);
            } else {
                emit(0x940E);
                pendingCalls_.push_back({emitPlaceholder(), e.name});
            }
            return;
        }
        diags_.push_back({file_, 1, 1, "error", "Undefined function '" + e.name + "'"});
    }

    int evalConstPin(const Expr& e) {
        long long v = 0;
        if (constValue(e, v)) return static_cast<int>(v);
        diags_.push_back({file_, 1, 1, "error",
            "Pin number must be a compile-time constant (use a number, #define, or a const global that is never reassigned)"});
        return -1;
    }

    // ---------------------------------------------------------------------
    // Statements
    // ---------------------------------------------------------------------
    void patchAll(const std::vector<size_t>& idx, uint16_t target) {
        for (size_t i : idx) words_[i] = target;
    }
    void emitBody(const std::vector<Stmt>& v) {
        for (const auto& c : v) emitStmt(c);
    }

    void emitStmt(const Stmt& s) {
        switch (s.kind) {
            case Stmt::Kind::Empty: break;
            case Stmt::Kind::Block: emitBody(s.body); break;
            case Stmt::Kind::VarDecl:
                emitDeclaration(s, false);
                break;
            case Stmt::Kind::AssignIndex: {
                emitExpr(s.expr);
                emit(push(24)); emit(push(25));
                int eb = emitIndexAddress(s.varName, s.index);
                emit(pop(23)); emit(pop(22));
                if (eb == 2) { emit(stZ(22, true)); emit(stZ(23, false)); }
                else emit(stZ(22, false));
                break;
            }
            case Stmt::Kind::Assign: {
                uint16_t addr = 0;
                if (!findVar(s.varName, addr)) addr = declareLocal(s.varName);
                emitExpr(s.expr);
                emit(sts(addr, 24));
                emit(sts(static_cast<uint16_t>(addr + 1), 25));
                break;
            }
            case Stmt::Kind::ExprStmt:
                emitExpr(s.expr);
                break;
            case Stmt::Kind::If: {
                emitExpr(s.expr);
                size_t jz = emitJmpIfZero();
                emitBody(s.body);
                if (s.elseBody.empty()) {
                    patchJmp(jz, pc());
                } else {
                    size_t jEnd = emitJmp();
                    patchJmp(jz, pc());
                    emitBody(s.elseBody);
                    patchJmp(jEnd, pc());
                }
                break;
            }
            case Stmt::Kind::While: {
                uint16_t top = pc();
                emitExpr(s.expr);
                size_t jz = emitJmpIfZero();
                loops_.push_back({});
                emitBody(s.body);
                LoopCtx ctx = std::move(loops_.back());
                loops_.pop_back();
                patchAll(ctx.continues, top);
                patchJmp(emitJmp(), top);
                patchJmp(jz, pc());
                patchAll(ctx.breaks, pc());
                break;
            }
            case Stmt::Kind::For: {
                if (s.initStmt) emitStmt(*s.initStmt);
                uint16_t top = pc();
                emitExpr(s.expr);
                size_t jz = emitJmpIfZero();
                loops_.push_back({});
                emitBody(s.body);
                LoopCtx ctx = std::move(loops_.back());
                loops_.pop_back();
                patchAll(ctx.continues, pc());
                if (s.stepStmt) emitStmt(*s.stepStmt);
                patchJmp(emitJmp(), top);
                patchJmp(jz, pc());
                patchAll(ctx.breaks, pc());
                break;
            }
            case Stmt::Kind::DoWhile: {
                uint16_t top = pc();
                loops_.push_back({});
                emitBody(s.body);
                LoopCtx ctx = std::move(loops_.back());
                loops_.pop_back();
                patchAll(ctx.continues, pc());
                emitExpr(s.expr);
                patchJmp(emitJmpIfNonZero(), top);
                patchAll(ctx.breaks, pc());
                break;
            }
            case Stmt::Kind::Switch: {
                emitExpr(s.expr);
                std::vector<size_t> caseJmps;
                for (const auto& c : s.body) {
                    if (c.kind != Stmt::Kind::Case) continue;
                    long long v = 0;
                    if (!constValue(c.expr, v)) {
                        diags_.push_back({file_, c.line, 1, "error", "case label does not reduce to an integer constant"});
                    }
                    emit(ldi(22, static_cast<uint8_t>(v & 0xFF)));
                    emit(ldi(23, static_cast<uint8_t>((v >> 8) & 0xFF)));
                    emit(cpw(24, 22));
                    emit(cpcw(25, 23));
                    emit(brne(2));
                    caseJmps.push_back(emitJmp());
                }
                size_t defaultJmp = emitJmp();
                LoopCtx sw;
                sw.isSwitch = true;
                loops_.push_back(std::move(sw));
                size_t ci = 0;
                bool hasDefault = false;
                for (const auto& c : s.body) {
                    if (c.kind == Stmt::Kind::Case) {
                        patchJmp(caseJmps[ci++], pc());
                    } else if (c.kind == Stmt::Kind::Default) {
                        patchJmp(defaultJmp, pc());
                        hasDefault = true;
                    } else {
                        emitStmt(c);
                    }
                }
                LoopCtx done = std::move(loops_.back());
                loops_.pop_back();
                if (!hasDefault) patchJmp(defaultJmp, pc());
                patchAll(done.breaks, pc());
                break;
            }
            case Stmt::Kind::Break:
                if (loops_.empty()) {
                    diags_.push_back({file_, s.line, s.col, "error", "break statement not within loop or switch"});
                } else {
                    loops_.back().breaks.push_back(emitJmp());
                }
                break;
            case Stmt::Kind::Continue: {
                bool placed = false;
                for (size_t i = loops_.size(); i-- > 0;) {
                    if (!loops_[i].isSwitch) {
                        loops_[i].continues.push_back(emitJmp());
                        placed = true;
                        break;
                    }
                }
                if (!placed) diags_.push_back({file_, s.line, s.col, "error", "continue statement not within a loop"});
                break;
            }
            case Stmt::Kind::Case:
            case Stmt::Kind::Default:
                diags_.push_back({file_, s.line, s.col, "error", "case/default label not within a switch statement"});
                break;
            case Stmt::Kind::Return:
                emitExpr(s.expr);
                emit(0x9508);
                break;
        }
    }
};

// -----------------------------------------------------------------------------
// RP2040 ARMv6-M Thumb-1 Machine Code Generator (SRAM 0x20000000 UF2-bootable)
// -----------------------------------------------------------------------------

class Rp2040Emitter {
public:
    explicit Rp2040Emitter(std::vector<Diagnostic>& diags, const std::string& file)
        : diags_(diags), file_(file) {}

    bool generate(const Program& prog, std::vector<uint8_t>& outBin) {
        // Vector table (16 words = 64 bytes) at 0x20000000:
        // [0] Initial MSP = 0x20042000
        // [1] Reset_Handler = 0x20000040 | 1
        words_.assign(32, 0); // 64 bytes
        setWord(0, 0x20042000u);
        setWord(1, 0x20000041u);
        for (size_t v = 2; v < 16; ++v) setWord(v, 0x20000041u);

        // Literal pool patches recorded and appended at end
        // Reset handler starts at byte offset 0x40:
        // 1. Deassert RESETS for IO_BANK0 (bit 5) and PADS_BANK0 (bit 8) via 0x4000C000
        emitLoadLit(0, 0x4000C000u); // r0 = RESETS->RESET
        emitLoadLit(1, ~((1u << 5) | (1u << 8)));
        emitHalf(0x6802);            // LDR r2, [r0, #0]
        emitHalf(0x400A);            // ANDS r2, r1
        emitHalf(0x6002);            // STR r2, [r0, #0]

        // Emit setup + loop check
        bool hasSetup = false, hasLoop = false;
        for (const auto& f : prog.functions) {
            if (f.name == "setup") {
                hasSetup = true;
                for (const auto& s : f.body) emitThumbStmt(s);
            }
        }
        uint32_t loopByteOff = static_cast<uint32_t>(words_.size() * 2);
        for (const auto& f : prog.functions) {
            if (f.name == "loop") {
                hasLoop = true;
                for (const auto& s : f.body) emitThumbStmt(s);
            }
        }
        if (!hasSetup && !hasLoop) {
            diags_.push_back({file_, 1, 1, "error", "Undefined reference to setup() or loop()"});
            return false;
        }
        int32_t backRel = (static_cast<int32_t>(loopByteOff) - static_cast<int32_t>(words_.size() * 2 + 4)) / 2;
        emitHalf(static_cast<uint16_t>(0xE000 | (backRel & 0x07FF))); // B loop

        // Pad to 4-byte alignment and emit literal pool
        if (words_.size() % 2 != 0) emitHalf(0x46C0); // NOP
        for (auto& patch : litPatches_) {
            uint32_t litWordAddr = static_cast<uint32_t>(words_.size() * 2);
            uint32_t pcAligned = ((patch.instrHalfIdx * 2 + 4) & ~3u);
            uint32_t imm8 = (litWordAddr - pcAligned) / 4;
            words_[patch.instrHalfIdx] = static_cast<uint16_t>(0x4800 | (patch.reg << 8) | (imm8 & 0xFF));
            words_.push_back(static_cast<uint16_t>(patch.val & 0xFFFF));
            words_.push_back(static_cast<uint16_t>(patch.val >> 16));
        }

        outBin.reserve(words_.size() * 2);
        for (uint16_t hw : words_) {
            outBin.push_back(static_cast<uint8_t>(hw & 0xFF));
            outBin.push_back(static_cast<uint8_t>(hw >> 8));
        }
        return diags_.empty();
    }

private:
    struct LitPatch { size_t instrHalfIdx; int reg; uint32_t val; };
    std::vector<Diagnostic>& diags_;
    std::string file_;
    std::vector<uint16_t> words_;
    std::vector<LitPatch> litPatches_;

    void setWord(size_t wordIdx, uint32_t v) {
        words_[wordIdx * 2] = static_cast<uint16_t>(v & 0xFFFF);
        words_[wordIdx * 2 + 1] = static_cast<uint16_t>(v >> 16);
    }
    void emitHalf(uint16_t hw) { words_.push_back(hw); }
    void emitLoadLit(int reg, uint32_t val) {
        litPatches_.push_back({words_.size(), reg, val});
        emitHalf(0x4800);
    }

    void emitThumbStmt(const Stmt& s) {
        if (s.kind == Stmt::Kind::Block) {
            for (const auto& c : s.body) emitThumbStmt(c);
        } else if (s.kind == Stmt::Kind::ExprStmt && s.expr.kind == Expr::Kind::Call) {
            const auto& e = s.expr;
            if (e.name == "pinMode" && e.args.size() == 2) {
                int pin = (e.args[0].kind == Expr::Kind::Num) ? static_cast<int>(e.args[0].numVal) : 25;
                pin = std::clamp(pin, 0, 29);
                // Set IO_BANK0 GPIO_CTRL funcsel = 5 (SIO): 0x40014004 + pin*8
                emitLoadLit(0, 0x40014004u + static_cast<uint32_t>(pin) * 8u);
                emitHalf(0x2105); // MOVS r1, #5
                emitHalf(0x6001); // STR r1, [r0, #0]
                if (e.args[1].kind == Expr::Kind::Num && e.args[1].numVal == 1) {
                    emitLoadLit(0, 0xD0000024u); // SIO_GPIO_OE_SET
                } else {
                    emitLoadLit(0, 0xD0000028u); // SIO_GPIO_OE_CLR
                }
                emitLoadLit(1, 1u << pin);
                emitHalf(0x6001);
            } else if (e.name == "digitalWrite" && e.args.size() == 2) {
                int pin = (e.args[0].kind == Expr::Kind::Num) ? static_cast<int>(e.args[0].numVal) : 25;
                pin = std::clamp(pin, 0, 29);
                uint32_t regAddr = (e.args[1].numVal != 0) ? 0xD0000014u /* OUT_SET */ : 0xD0000018u /* OUT_CLR */;
                emitLoadLit(0, regAddr);
                emitLoadLit(1, 1u << pin);
                emitHalf(0x6001);
            } else if (e.name == "delay" && e.args.size() == 1) {
                uint32_t ms = static_cast<uint32_t>(std::max<long long>(1, e.args[0].numVal));
                // 125 MHz / ~4 cyc per loop -> ~31250 per ms
                uint32_t iters = ms * 31250u;
                emitLoadLit(2, iters);
                emitHalf(0x3A01); // SUBS r2, #1
                emitHalf(0xD1FD); // BNE -3 (to SUBS r2, #1)
            }
        }
    }
};

} // namespace ardroid_cc

// -----------------------------------------------------------------------------
// CLI Entry Point (Cross-compiled as Android Bionic PIE libardroid_avrcc.so)
// -----------------------------------------------------------------------------

int main(int argc, char** argv) {
    using namespace ardroid_cc;

    std::string target = "avr";
    std::string mcu = "atmega328p";
    std::string outPath;
    std::vector<std::string> inputs;
    std::map<std::string, long long> cliMacros;

    for (int i = 1; i < argc; ++i) {
        std::string a = argv[i];
        if (a == "--version" || a == "-v") {
#if defined(__aarch64__)
            const char* hostArch = "aarch64-linux-android";
#elif defined(__arm__)
            const char* hostArch = "armv7a-linux-androideabi";
#elif defined(__x86_64__)
            const char* hostArch = "x86_64-linux-android";
#else
            const char* hostArch = "host-unknown";
#endif
            std::cout << "ardroid-avrcc 1.0.0 (" << hostArch
                      << " Bionic PIE; pageSize=" << ::getpagesize()
                      << "; targets=avr,rp2040)\n";
            return 0;
        }
        if (a.rfind("--target=", 0) == 0) {
            target = a.substr(9);
        } else if (a.rfind("-mmcu=", 0) == 0) {
            mcu = a.substr(6);
            if (mcu == "rp2040" || mcu == "rp2350") target = "rp2040";
        } else if (a.rfind("-DF_CPU=", 0) == 0) {
            long long f = 0;
            std::string v = a.substr(8);
            if (parseNumberLiteral(v, f) && f > 0) cliMacros["F_CPU"] = f;
        } else if (a.rfind("-D", 0) == 0) {
            std::string def = a.substr(2);
            auto eq = def.find('=');
            if (eq != std::string::npos) {
                long long v = 1;
                parseNumberLiteral(def.substr(eq + 1), v);
                cliMacros[def.substr(0, eq)] = v;
            } else if (!def.empty()) {
                cliMacros[def] = 1;
            }
        } else if (a == "-o" && i + 1 < argc) {
            outPath = argv[++i];
        } else if (a[0] != '-') {
            inputs.push_back(a);
        }
    }

    if (inputs.empty()) {
        std::cerr << "ardroid-avrcc: error: no input files\n";
        return 1;
    }
    if (outPath.empty()) {
        outPath = (target == "rp2040") ? "firmware.uf2" : "firmware.hex";
    }

    std::string combined;
    for (const auto& path : inputs) {
        std::ifstream ifs(path);
        if (!ifs) {
            std::cerr << "ardroid-avrcc: error: cannot open '" << path << "'\n";
            return 1;
        }
        std::ostringstream ss;
        ss << ifs.rdbuf();
        combined += ss.str() + "\n";
    }

    if (target == "rp2040") {
        cliMacros["LED_BUILTIN"] = 25;
    } else {
        cliMacros["LED_BUILTIN"] = 13;
    }

    std::vector<Token> tokens;
    std::vector<Diagnostic> diags;
    std::map<std::string, long long> macros;
    std::string displayFile = inputs.front();
    preprocessAndLex(combined, displayFile, cliMacros, macros, tokens, diags);
    if (!diags.empty()) {
        for (const auto& d : diags) {
            std::cerr << d.file << ":" << d.line << ":" << d.col << ": " << d.severity << ": " << d.message << "\n";
        }
        return 1;
    }

    Parser parser(tokens, displayFile, diags);
    Program prog = parser.parseProgram();
    if (!diags.empty()) {
        for (const auto& d : diags) {
            std::cerr << d.file << ":" << d.line << ":" << d.col << ": " << d.severity << ": " << d.message << "\n";
        }
        return 1;
    }

    if (target == "rp2040") {
        Rp2040Emitter emitter(diags, displayFile);
        std::vector<uint8_t> bin;
        if (!emitter.generate(prog, bin)) {
            for (const auto& d : diags) {
                std::cerr << d.file << ":" << d.line << ":" << d.col << ": " << d.severity << ": " << d.message << "\n";
            }
            return 1;
        }
        uint32_t familyId = (mcu == "rp2350") ? 0xe48bff59u : 0xe48bff56u;
        if (outPath.size() >= 4 && outPath.substr(outPath.size() - 4) == ".bin") {
            std::ofstream ofs(outPath, std::ios::binary);
            ofs.write(reinterpret_cast<const char*>(bin.data()), static_cast<std::streamsize>(bin.size()));
        } else {
            auto uf2 = buildUf2(bin, 0x20000000u, familyId);
            std::ofstream ofs(outPath, std::ios::binary);
            ofs.write(reinterpret_cast<const char*>(uf2.data()), static_cast<std::streamsize>(uf2.size()));
        }
        std::cout << "ardroid-avrcc: RP2040 Thumb-1 codegen OK (" << bin.size() << " bytes text -> " << outPath << ")\n";
    } else {
        AvrTarget avrTgt = getAvrTarget(mcu);
        AvrEmitter emitter(avrTgt, diags, displayFile);
        std::vector<uint8_t> bin;
        size_t dataBytes = 0;
        if (!emitter.generate(prog, bin, dataBytes)) {
            for (const auto& d : diags) {
                std::cerr << d.file << ":" << d.line << ":" << d.col << ": " << d.severity << ": " << d.message << "\n";
            }
            return 1;
        }
        std::string hex = emitIntelHex(bin);
        std::ofstream ofs(outPath);
        ofs << hex;
        std::cout << "ardroid-avrcc: AVR " << mcu << " codegen OK (text=" << bin.size()
                  << " bytes, data=" << dataBytes << " bytes -> " << outPath << ")\n";
    }

    return 0;
}
