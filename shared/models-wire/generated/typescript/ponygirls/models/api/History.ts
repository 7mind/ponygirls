import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'
import {Calls, Calls_JsonCodec, Calls_UEBACodec} from './Calls.js'
import {IndexSeries, IndexSeries_JsonCodec, IndexSeries_UEBACodec} from './IndexSeries.js'
import {Mark, Mark_JsonCodec, Mark_UEBACodec} from './Mark.js'

export class History implements BaboonGeneratedLatest {
    private readonly _version: number;
    private readonly _range: string;
    private readonly _from: string;
    private readonly _until: string;
    private readonly _stepSeconds: number;
    private readonly _covered: Array<number>;
    private readonly _calls: Array<Calls>;
    private readonly _index: IndexSeries;
    private readonly _marks: Array<Mark>;

    constructor(version: number, range: string, from_: string, until: string, stepSeconds: number, covered: Array<number>, calls: Array<Calls>, index: IndexSeries, marks: Array<Mark>) {
        this._version = version
        this._range = range
        this._from = from_
        this._until = until
        this._stepSeconds = stepSeconds
        this._covered = covered
        this._calls = calls
        this._index = index
        this._marks = marks
    }

    public get version(): number {
        return this._version;
    }
    public get range(): string {
        return this._range;
    }
    public get from_(): string {
        return this._from;
    }
    public get until(): string {
        return this._until;
    }
    public get stepSeconds(): number {
        return this._stepSeconds;
    }
    public get covered(): Array<number> {
        return this._covered;
    }
    public get calls(): Array<Calls> {
        return this._calls;
    }
    public get index(): IndexSeries {
        return this._index;
    }
    public get marks(): Array<Mark> {
        return this._marks;
    }

    public toJSON(): Record<string, unknown> {
        return {
            version: this._version,
            range: this._range,
            from: this._from,
            until: this._until,
            stepSeconds: this._stepSeconds,
            covered: this._covered,
            calls: this._calls,
            index: this._index,
            marks: this._marks
        };
    }

    public with(overrides: {version?: number; range?: string; from?: string; until?: string; stepSeconds?: number; covered?: Array<number>; calls?: Array<Calls>; index?: IndexSeries; marks?: Array<Mark>}): History {
        return new History(
            'version' in overrides ? overrides.version! : this._version,
            'range' in overrides ? overrides.range! : this._range,
            'from' in overrides ? overrides.from! : this._from,
            'until' in overrides ? overrides.until! : this._until,
            'stepSeconds' in overrides ? overrides.stepSeconds! : this._stepSeconds,
            'covered' in overrides ? overrides.covered! : this._covered,
            'calls' in overrides ? overrides.calls! : this._calls,
            'index' in overrides ? overrides.index! : this._index,
            'marks' in overrides ? overrides.marks! : this._marks
        );
    }

    public static fromPlain(obj: {version: number; range: string; from: string; until: string; stepSeconds: number; covered: Array<number>; calls: Array<Calls>; index: IndexSeries; marks: Array<Mark>}): History {
        return new History(
            obj.version,
            obj.range,
            obj.from,
            obj.until,
            obj.stepSeconds,
            obj.covered,
            obj.calls,
            obj.index,
            obj.marks
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return History.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return History.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/:#History'
    public baboonTypeIdentifier() {
        return History.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return History.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return History.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return History.BaboonMinReaderVersions
    }
    public static jsonCodec(): History_JsonCodec {
        return History_JsonCodec.instance
    }
    public static binCodec(): History_UEBACodec {
        return History_UEBACodec.instance
    }
}

export class History_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: History): unknown {
        if (this !== History_JsonCodec.lazyInstance.value) {
          return History_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "version": value.version,
            "range": value.range,
            "from": value.from_,
            "until": value.until,
            "stepSeconds": value.stepSeconds,
            "covered": Array.from(value.covered),
            "calls": Array.from(value.calls).map(item => Calls_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "index": IndexSeries_JsonCodec.instance.encode(BaboonCodecContext.Default, value.index),
            "marks": Array.from(value.marks).map(item => Mark_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): History {
        if (this !== History_JsonCodec .lazyInstance.value) {
            return History_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new History (
            BaboonJsonDecode.i32(obj["version"]),
            obj["range"] as string,
            obj["from"] as string,
            obj["until"] as string,
            BaboonJsonDecode.i32(obj["stepSeconds"]),
            (obj["covered"] as unknown[]).map(item => BaboonJsonDecode.i32(item)),
            (obj["calls"] as unknown[]).map(item => Calls_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            IndexSeries_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["index"]),
            (obj["marks"] as unknown[]).map(item => Mark_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return History_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return History_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/:#History'
    public baboonTypeIdentifier() {
        return History_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new History_JsonCodec())
    public static get instance(): History_JsonCodec {
        return History_JsonCodec.lazyInstance.value
    }
}

export class History_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: History, writer: BaboonBinWriter): void {
        if (this !== History_UEBACodec.lazyInstance.value) {
            History_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.version);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.range);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.from_);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.until);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.stepSeconds);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.covered).length);
            for (const item of value.covered) {
                BinTools.writeI32(buffer, item);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.calls).length);
            for (const item of value.calls) {
                Calls_UEBACodec.instance.encode(ctx, item, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                IndexSeries_UEBACodec.instance.encode(ctx, value.index, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.marks).length);
            for (const item of value.marks) {
                Mark_UEBACodec.instance.encode(ctx, item, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeI32(writer, value.version);
            BinTools.writeString(writer, value.range);
            BinTools.writeString(writer, value.from_);
            BinTools.writeString(writer, value.until);
            BinTools.writeI32(writer, value.stepSeconds);
            BinTools.writeI32(writer, Array.from(value.covered).length);
            for (const item of value.covered) {
                BinTools.writeI32(writer, item);
            }
            BinTools.writeI32(writer, Array.from(value.calls).length);
            for (const item of value.calls) {
                Calls_UEBACodec.instance.encode(ctx, item, writer);
            }
            IndexSeries_UEBACodec.instance.encode(ctx, value.index, writer);
            BinTools.writeI32(writer, Array.from(value.marks).length);
            for (const item of value.marks) {
                Mark_UEBACodec.instance.encode(ctx, item, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): History {
        if (this !== History_UEBACodec .lazyInstance.value) {
            return History_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 7);
        if (ctx.useIndices && indexCount !== 7) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const version = BinTools.readI32(reader);
        const range = BinTools.readString(reader);
        const from_ = BinTools.readString(reader);
        const until = BinTools.readString(reader);
        const stepSeconds = BinTools.readI32(reader);
        const covered = Array.from({ length: BinTools.readCount(reader) }, () => BinTools.readI32(reader));
        const calls = Array.from({ length: BinTools.readCount(reader) }, () => Calls_UEBACodec.instance.decode(ctx, reader));
        const index = IndexSeries_UEBACodec.instance.decode(ctx, reader);
        const marks = Array.from({ length: BinTools.readCount(reader) }, () => Mark_UEBACodec.instance.decode(ctx, reader));
        return new History(
            version,
            range,
            from_,
            until,
            stepSeconds,
            covered,
            calls,
            index,
            marks,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return History_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return History_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/:#History'
    public baboonTypeIdentifier() {
        return History_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new History_UEBACodec())
    public static get instance(): History_UEBACodec {
        return History_UEBACodec.lazyInstance.value
    }
}