import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {TruncationLimit, TruncationLimit_JsonCodec, TruncationLimit_UEBACodec} from './TruncationLimit.js'

export class Truncation implements BaboonGeneratedLatest {
    private readonly _content: string;
    private readonly _truncated: boolean;
    private readonly _truncatedBy: TruncationLimit | undefined;
    private readonly _totalLines: number;
    private readonly _totalBytes: number;
    private readonly _outputLines: number;
    private readonly _outputBytes: number;
    private readonly _lastLinePartial: boolean;
    private readonly _firstLineExceedsLimit: boolean;
    private readonly _maxLines: number;
    private readonly _maxBytes: number;

    constructor(content: string, truncated: boolean, truncatedBy: TruncationLimit | undefined, totalLines: number, totalBytes: number, outputLines: number, outputBytes: number, lastLinePartial: boolean, firstLineExceedsLimit: boolean, maxLines: number, maxBytes: number) {
        this._content = content
        this._truncated = truncated
        this._truncatedBy = truncatedBy
        this._totalLines = totalLines
        this._totalBytes = totalBytes
        this._outputLines = outputLines
        this._outputBytes = outputBytes
        this._lastLinePartial = lastLinePartial
        this._firstLineExceedsLimit = firstLineExceedsLimit
        this._maxLines = maxLines
        this._maxBytes = maxBytes
    }

    public get content(): string {
        return this._content;
    }
    public get truncated(): boolean {
        return this._truncated;
    }
    public get truncatedBy(): TruncationLimit | undefined {
        return this._truncatedBy;
    }
    public get totalLines(): number {
        return this._totalLines;
    }
    public get totalBytes(): number {
        return this._totalBytes;
    }
    public get outputLines(): number {
        return this._outputLines;
    }
    public get outputBytes(): number {
        return this._outputBytes;
    }
    public get lastLinePartial(): boolean {
        return this._lastLinePartial;
    }
    public get firstLineExceedsLimit(): boolean {
        return this._firstLineExceedsLimit;
    }
    public get maxLines(): number {
        return this._maxLines;
    }
    public get maxBytes(): number {
        return this._maxBytes;
    }

    public toJSON(): Record<string, unknown> {
        return {
            content: this._content,
            truncated: this._truncated,
            truncatedBy: this._truncatedBy !== undefined ? this._truncatedBy : undefined,
            totalLines: this._totalLines,
            totalBytes: this._totalBytes,
            outputLines: this._outputLines,
            outputBytes: this._outputBytes,
            lastLinePartial: this._lastLinePartial,
            firstLineExceedsLimit: this._firstLineExceedsLimit,
            maxLines: this._maxLines,
            maxBytes: this._maxBytes
        };
    }

    public with(overrides: {content?: string; truncated?: boolean; truncatedBy?: TruncationLimit | undefined; totalLines?: number; totalBytes?: number; outputLines?: number; outputBytes?: number; lastLinePartial?: boolean; firstLineExceedsLimit?: boolean; maxLines?: number; maxBytes?: number}): Truncation {
        return new Truncation(
            'content' in overrides ? overrides.content! : this._content,
            'truncated' in overrides ? overrides.truncated! : this._truncated,
            'truncatedBy' in overrides ? overrides.truncatedBy! : this._truncatedBy,
            'totalLines' in overrides ? overrides.totalLines! : this._totalLines,
            'totalBytes' in overrides ? overrides.totalBytes! : this._totalBytes,
            'outputLines' in overrides ? overrides.outputLines! : this._outputLines,
            'outputBytes' in overrides ? overrides.outputBytes! : this._outputBytes,
            'lastLinePartial' in overrides ? overrides.lastLinePartial! : this._lastLinePartial,
            'firstLineExceedsLimit' in overrides ? overrides.firstLineExceedsLimit! : this._firstLineExceedsLimit,
            'maxLines' in overrides ? overrides.maxLines! : this._maxLines,
            'maxBytes' in overrides ? overrides.maxBytes! : this._maxBytes
        );
    }

    public static fromPlain(obj: {content: string; truncated: boolean; truncatedBy: TruncationLimit | undefined; totalLines: number; totalBytes: number; outputLines: number; outputBytes: number; lastLinePartial: boolean; firstLineExceedsLimit: boolean; maxLines: number; maxBytes: number}): Truncation {
        return new Truncation(
            obj.content,
            obj.truncated,
            obj.truncatedBy,
            obj.totalLines,
            obj.totalBytes,
            obj.outputLines,
            obj.outputBytes,
            obj.lastLinePartial,
            obj.firstLineExceedsLimit,
            obj.maxLines,
            obj.maxBytes
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Truncation.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return Truncation.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/:#Truncation'
    public baboonTypeIdentifier() {
        return Truncation.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return Truncation.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return Truncation.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return Truncation.BaboonMinReaderVersions
    }
    public static jsonCodec(): Truncation_JsonCodec {
        return Truncation_JsonCodec.instance
    }
    public static binCodec(): Truncation_UEBACodec {
        return Truncation_UEBACodec.instance
    }
}

export class Truncation_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Truncation): unknown {
        if (this !== Truncation_JsonCodec.lazyInstance.value) {
          return Truncation_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "content": value.content,
            "truncated": value.truncated,
            "truncatedBy": value.truncatedBy === undefined ? null : TruncationLimit_JsonCodec.instance.encode(BaboonCodecContext.Default, value.truncatedBy),
            "totalLines": value.totalLines,
            "totalBytes": value.totalBytes,
            "outputLines": value.outputLines,
            "outputBytes": value.outputBytes,
            "lastLinePartial": value.lastLinePartial,
            "firstLineExceedsLimit": value.firstLineExceedsLimit,
            "maxLines": value.maxLines,
            "maxBytes": value.maxBytes,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Truncation {
        if (this !== Truncation_JsonCodec .lazyInstance.value) {
            return Truncation_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Truncation (
            obj["content"] as string,
            obj["truncated"] as boolean,
            obj["truncatedBy"] === undefined || obj["truncatedBy"] === null ? undefined : obj["truncatedBy"] === undefined || obj["truncatedBy"] === null ? undefined : TruncationLimit_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["truncatedBy"]),
            obj["totalLines"] as number,
            obj["totalBytes"] as number,
            obj["outputLines"] as number,
            obj["outputBytes"] as number,
            obj["lastLinePartial"] as boolean,
            obj["firstLineExceedsLimit"] as boolean,
            obj["maxLines"] as number,
            obj["maxBytes"] as number,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Truncation_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return Truncation_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/:#Truncation'
    public baboonTypeIdentifier() {
        return Truncation_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Truncation_JsonCodec())
    public static get instance(): Truncation_JsonCodec {
        return Truncation_JsonCodec.lazyInstance.value
    }
}

export class Truncation_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Truncation, writer: BaboonBinWriter): void {
        if (this !== Truncation_UEBACodec.lazyInstance.value) {
            Truncation_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.content);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.truncated);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.truncatedBy === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                TruncationLimit_UEBACodec.instance.encode(ctx, value.truncatedBy, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([2, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeF64(buffer, value.totalLines);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeF64(buffer, value.totalBytes);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeF64(buffer, value.outputLines);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeF64(buffer, value.outputBytes);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.lastLinePartial);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.firstLineExceedsLimit);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeF64(buffer, value.maxLines);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeF64(buffer, value.maxBytes);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.content);
            BinTools.writeBool(writer, value.truncated);
            if (value.truncatedBy === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                TruncationLimit_UEBACodec.instance.encode(ctx, value.truncatedBy, writer);
            }
            BinTools.writeF64(writer, value.totalLines);
            BinTools.writeF64(writer, value.totalBytes);
            BinTools.writeF64(writer, value.outputLines);
            BinTools.writeF64(writer, value.outputBytes);
            BinTools.writeBool(writer, value.lastLinePartial);
            BinTools.writeBool(writer, value.firstLineExceedsLimit);
            BinTools.writeF64(writer, value.maxLines);
            BinTools.writeF64(writer, value.maxBytes);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Truncation {
        if (this !== Truncation_UEBACodec .lazyInstance.value) {
            return Truncation_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const content = BinTools.readString(reader);
        const truncated = BinTools.readBool(reader);
        const truncatedBy = (!BinTools.readBool(reader) ? undefined : TruncationLimit_UEBACodec.instance.decode(ctx, reader));
        const totalLines = BinTools.readF64(reader);
        const totalBytes = BinTools.readF64(reader);
        const outputLines = BinTools.readF64(reader);
        const outputBytes = BinTools.readF64(reader);
        const lastLinePartial = BinTools.readBool(reader);
        const firstLineExceedsLimit = BinTools.readBool(reader);
        const maxLines = BinTools.readF64(reader);
        const maxBytes = BinTools.readF64(reader);
        return new Truncation(
            content,
            truncated,
            truncatedBy,
            totalLines,
            totalBytes,
            outputLines,
            outputBytes,
            lastLinePartial,
            firstLineExceedsLimit,
            maxLines,
            maxBytes,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Truncation_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return Truncation_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/:#Truncation'
    public baboonTypeIdentifier() {
        return Truncation_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Truncation_UEBACodec())
    public static get instance(): Truncation_UEBACodec {
        return Truncation_UEBACodec.lazyInstance.value
    }
}