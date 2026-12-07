package com.lumi.pocket.theme;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/** An import-free WebAssembly profile for synchronous, bounded surface and interaction functions.
 * Functions have type (i32,i32,i32,i32)->i32. Validation and decoding happen once per module.
 */
public final class ScalarWasm {
    public static final int MAX_BYTES = 16384;
    private static final int MAX_FUNCTIONS = 16;
    private static final int MAX_OPS = 128;
    private static final int MAX_STACK = 32;

    private final Map<String, Function> exports;
    private ScalarWasm(Map<String, Function> exports) { this.exports = exports; }

    public Function function(String name) {
        Function fn = exports.get(name);
        require(fn != null, "missing export: " + name);
        return fn;
    }

    public Function functionOrNull(String name) {
        return exports.get(name);
    }

    private static void require(boolean valid, String message) {
        if (!valid) throw new IllegalArgumentException(message);
    }

    public static ScalarWasm load(byte[] bytes) {
        require(bytes.length <= MAX_BYTES, "module byte limit");
        Reader file = new Reader(bytes, 0, bytes.length);
        for (int b : new int[]{0,97,115,109,1,0,0,0}) require(file.read() == b, "Wasm header");
        Reader types = file.section(1);
        require(types.unsigned() == 1 && types.read() == 0x60 && types.unsigned() == 4, "function type");
        for (int i = 0; i < 4; i++) require(types.read() == 0x7f, "i32 parameter");
        require(types.unsigned() == 1 && types.read() == 0x7f, "i32 result");
        types.finish();
        Reader funcs = file.section(3);
        int count = funcs.unsigned();
        require(count > 0 && count <= MAX_FUNCTIONS, "function count");
        for (int i = 0; i < count; i++) require(funcs.unsigned() == 0, "type index");
        funcs.finish();

        Reader names = file.section(7);
        int exportCount = names.unsigned();
        require(exportCount > 0 && exportCount <= MAX_FUNCTIONS, "export count");
        Map<String,Integer> indices = new HashMap<>();
        for (int i = 0; i < exportCount; i++) {
            String name = names.name();
            require(names.read() == 0, "only function exports");
            int index = names.unsigned();
            require(index < count && indices.put(name, index) == null, "invalid or duplicate export");
        }
        names.finish();
        Reader code = file.section(10);
        require(code.unsigned() == count, "code count");
        Function[] bodies = new Function[count];
        for (int i = 0; i < count; i++) bodies[i] = decode(code.slice());
        code.finish();
        file.finish();
        Map<String, Function> functions = new HashMap<>();
        for (Map.Entry<String,Integer> e : indices.entrySet()) functions.put(e.getKey(), bodies[e.getValue()]);
        return new ScalarWasm(functions);
    }

    private static Function decode(Reader body) {
        require(body.unsigned() == 0, "extra locals");
        int[] ops = new int[MAX_OPS];
        int[] args = new int[MAX_OPS];
        int pc = 0, depth = 0, peak = 0, parameterMask = 0;
        while (true) {
            int op = body.read();
            if (op == 0x0b) break;
            require(pc < MAX_OPS, "instruction limit");
            ops[pc] = op;
            switch (op) {
                case 0x20:
                    args[pc] = body.unsigned();
                    require(args[pc] < 4, "parameter index");
                    parameterMask |= 1 << args[pc];
                    depth++;
                    break;
                case 0x41: args[pc] = body.signed(); depth++; break;
                case 0x1b: require(depth >= 3, "select operands"); depth -= 2; break;
                case 0x46: case 0x48: case 0x4a: case 0x6a: case 0x6b: case 0x6c:
                case 0x71: case 0x72: case 0x73: case 0x74: case 0x75: case 0x76:
                    require(depth >= 2, "binary operands");
                    depth--;
                    break;
                default: throw new IllegalArgumentException("unsupported Wasm opcode " + op);
            }
            require(depth <= MAX_STACK, "operand stack limit");
            peak = Math.max(peak, depth);
            pc++;
        }
        require(depth == 1, "expected exactly one result");
        body.finish();
        return new Function(Arrays.copyOf(ops, pc), Arrays.copyOf(args, pc), peak, parameterMask);
    }

    public static final class Function {
        private final int[] ops, args;
        private final ThreadLocal<int[]> stack;
        private final int parameterMask;
        private Function(int[] ops, int[] args, int depth, int parameterMask) {
            this.ops = ops;
            this.args = args;
            this.stack = ThreadLocal.withInitial(() -> new int[depth]);
            this.parameterMask = parameterMask;
        }
        public int instructionCount() { return ops.length; }
        public boolean usesParameter(int index) {
            return index >= 0 && index < 4 && (parameterMask & (1 << index)) != 0;
        }
        public int call(int a, int b, int c, int d) {
            int[] values = stack.get();
            int height = 0;
            for (int pc = 0; pc < ops.length; pc++) {
                int op = ops[pc];
                if (op == 0x20) {
                    int i = args[pc];
                    values[height++] = i == 0 ? a : i == 1 ? b : i == 2 ? c : d;
                } else if (op == 0x41) {
                    values[height++] = args[pc];
                } else if (op == 0x1b) {
                    int condition = values[--height];
                    int second = values[--height];
                    if (condition == 0) values[height - 1] = second;
                } else {
                    int right = values[--height], left = values[height-1];
                    switch (op) {
                        case 0x46: left = left == right ? 1 : 0; break;
                        case 0x48: left = left < right ? 1 : 0; break;
                        case 0x4a: left = left > right ? 1 : 0; break;
                        case 0x6a: left += right; break;
                        case 0x6b: left -= right; break;
                        case 0x6c: left *= right; break;
                        case 0x71: left &= right; break;
                        case 0x72: left |= right; break;
                        case 0x73: left ^= right; break;
                        case 0x74: left <<= right; break;
                        case 0x75: left >>= right; break;
                        case 0x76: left >>>= right; break;
                        default: throw new AssertionError(op);
                    }
                    values[height-1] = left;
                }
            }
            return values[0];
        }
    }

    private static final class Reader {
        final byte[] bytes;
        int pos;
        final int end;
        Reader(byte[] bytes, int pos, int end) { this.bytes = bytes; this.pos = pos; this.end = end; }
        int read() {
            require(pos < end, "unexpected end of module");
            return bytes[pos++] & 255;
        }
        int unsigned() {
            long value = leb(false);
            require(value <= Integer.MAX_VALUE, "index or length overflow");
            return (int)value;
        }
        int signed() { return (int)leb(true); }
        long leb(boolean signed) {
            long value = 0;
            for (int shift = 0; shift <= 28; shift += 7) {
                int b = read();
                value |= (long)(b & 127) << shift;
                if ((b & 128) == 0) {
                    if (signed && (b & 64) != 0) value |= -1L << (shift+7);
                    require(value >= Integer.MIN_VALUE && value <= (signed ? Integer.MAX_VALUE : 0xffffffffL), "invalid LEB32");
                    return value;
                }
            }
            throw new IllegalArgumentException("invalid LEB32 length");
        }
        Reader slice() {
            int len = unsigned();
            require(len <= end-pos, "section length");
            Reader result = new Reader(bytes, pos, pos+len);
            pos += len;
            return result;
        }
        Reader section(int id) { require(read() == id, "expected section " + id); return slice(); }
        String name() {
            Reader part = slice();
            require(part.end-part.pos <= 48, "export name length");
            String name = new String(bytes, part.pos, part.end-part.pos, StandardCharsets.US_ASCII);
            require(name.matches("[a-z][a-z0-9_]{0,47}"), "invalid export name");
            return name;
        }
        void finish() { require(pos == end, "unexpected trailing data"); }
    }
}
