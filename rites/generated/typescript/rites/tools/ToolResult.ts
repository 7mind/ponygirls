import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {ToolDetails, ToolDetails_JsonCodec, ToolDetails_UEBACodec} from './ToolDetails.js'
import {ToolImage, ToolImage_JsonCodec, ToolImage_UEBACodec} from './ToolImage.js'
import {ToolOutput, ToolOutput_JsonCodec, ToolOutput_UEBACodec} from './ToolOutput.js'
import {ToolUsage, ToolUsage_JsonCodec, ToolUsage_UEBACodec} from './ToolUsage.js'

export class ToolResult implements BaboonGeneratedLatest {
    private readonly _text: string;
    private readonly _textSignature: string | undefined;
    private readonly _image: ToolImage | undefined;
    private readonly _details: ToolDetails | undefined;
    private readonly _structuredContent: ToolOutput | undefined;
    private readonly _usage: ToolUsage | undefined;
    private readonly _isError: boolean | undefined;
    private readonly _terminate: boolean | undefined;

    constructor(text: string, textSignature: string | undefined, image: ToolImage | undefined, details: ToolDetails | undefined, structuredContent: ToolOutput | undefined, usage: ToolUsage | undefined, isError: boolean | undefined, terminate: boolean | undefined) {
        this._text = text
        this._textSignature = textSignature
        this._image = image
        this._details = details
        this._structuredContent = structuredContent
        this._usage = usage
        this._isError = isError
        this._terminate = terminate
    }

    public get text(): string {
        return this._text;
    }
    public get textSignature(): string | undefined {
        return this._textSignature;
    }
    public get image(): ToolImage | undefined {
        return this._image;
    }
    public get details(): ToolDetails | undefined {
        return this._details;
    }
    public get structuredContent(): ToolOutput | undefined {
        return this._structuredContent;
    }
    public get usage(): ToolUsage | undefined {
        return this._usage;
    }
    public get isError(): boolean | undefined {
        return this._isError;
    }
    public get terminate(): boolean | undefined {
        return this._terminate;
    }

    public toJSON(): Record<string, unknown> {
        return {
            text: this._text,
            textSignature: this._textSignature !== undefined ? this._textSignature : undefined,
            image: this._image !== undefined ? this._image : undefined,
            details: this._details !== undefined ? this._details : undefined,
            structuredContent: this._structuredContent !== undefined ? this._structuredContent : undefined,
            usage: this._usage !== undefined ? this._usage : undefined,
            isError: this._isError !== undefined ? this._isError : undefined,
            terminate: this._terminate !== undefined ? this._terminate : undefined
        };
    }

    public with(overrides: {text?: string; textSignature?: string | undefined; image?: ToolImage | undefined; details?: ToolDetails | undefined; structuredContent?: ToolOutput | undefined; usage?: ToolUsage | undefined; isError?: boolean | undefined; terminate?: boolean | undefined}): ToolResult {
        return new ToolResult(
            'text' in overrides ? overrides.text! : this._text,
            'textSignature' in overrides ? overrides.textSignature! : this._textSignature,
            'image' in overrides ? overrides.image! : this._image,
            'details' in overrides ? overrides.details! : this._details,
            'structuredContent' in overrides ? overrides.structuredContent! : this._structuredContent,
            'usage' in overrides ? overrides.usage! : this._usage,
            'isError' in overrides ? overrides.isError! : this._isError,
            'terminate' in overrides ? overrides.terminate! : this._terminate
        );
    }

    public static fromPlain(obj: {text: string; textSignature: string | undefined; image: ToolImage | undefined; details: ToolDetails | undefined; structuredContent: ToolOutput | undefined; usage: ToolUsage | undefined; isError: boolean | undefined; terminate: boolean | undefined}): ToolResult {
        return new ToolResult(
            obj.text,
            obj.textSignature,
            obj.image,
            obj.details,
            obj.structuredContent,
            obj.usage,
            obj.isError,
            obj.terminate
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/:#ToolResult'
    public baboonTypeIdentifier() {
        return ToolResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return ToolResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return ToolResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return ToolResult.BaboonMinReaderVersions
    }
    public static jsonCodec(): ToolResult_JsonCodec {
        return ToolResult_JsonCodec.instance
    }
    public static binCodec(): ToolResult_UEBACodec {
        return ToolResult_UEBACodec.instance
    }
}

export class ToolResult_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ToolResult): unknown {
        if (this !== ToolResult_JsonCodec.lazyInstance.value) {
          return ToolResult_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "text": value.text,
            "textSignature": value.textSignature === undefined ? null : value.textSignature,
            "image": value.image === undefined ? null : ToolImage_JsonCodec.instance.encode(BaboonCodecContext.Default, value.image),
            "details": value.details === undefined ? null : ToolDetails_JsonCodec.instance.encode(BaboonCodecContext.Default, value.details),
            "structuredContent": value.structuredContent === undefined ? null : ToolOutput_JsonCodec.instance.encode(BaboonCodecContext.Default, value.structuredContent),
            "usage": value.usage === undefined ? null : ToolUsage_JsonCodec.instance.encode(BaboonCodecContext.Default, value.usage),
            "isError": value.isError === undefined ? null : value.isError,
            "terminate": value.terminate === undefined ? null : value.terminate,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ToolResult {
        if (this !== ToolResult_JsonCodec .lazyInstance.value) {
            return ToolResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ToolResult (
            obj["text"] as string,
            obj["textSignature"] === undefined || obj["textSignature"] === null ? undefined : obj["textSignature"] === undefined || obj["textSignature"] === null ? undefined : obj["textSignature"] as string,
            obj["image"] === undefined || obj["image"] === null ? undefined : obj["image"] === undefined || obj["image"] === null ? undefined : ToolImage_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["image"]),
            obj["details"] === undefined || obj["details"] === null ? undefined : obj["details"] === undefined || obj["details"] === null ? undefined : ToolDetails_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["details"]),
            obj["structuredContent"] === undefined || obj["structuredContent"] === null ? undefined : obj["structuredContent"] === undefined || obj["structuredContent"] === null ? undefined : ToolOutput_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["structuredContent"]),
            obj["usage"] === undefined || obj["usage"] === null ? undefined : obj["usage"] === undefined || obj["usage"] === null ? undefined : ToolUsage_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["usage"]),
            obj["isError"] === undefined || obj["isError"] === null ? undefined : obj["isError"] === undefined || obj["isError"] === null ? undefined : obj["isError"] as boolean,
            obj["terminate"] === undefined || obj["terminate"] === null ? undefined : obj["terminate"] === undefined || obj["terminate"] === null ? undefined : obj["terminate"] as boolean,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/:#ToolResult'
    public baboonTypeIdentifier() {
        return ToolResult_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ToolResult_JsonCodec())
    public static get instance(): ToolResult_JsonCodec {
        return ToolResult_JsonCodec.lazyInstance.value
    }
}

export class ToolResult_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ToolResult, writer: BaboonBinWriter): void {
        if (this !== ToolResult_UEBACodec.lazyInstance.value) {
            ToolResult_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.text);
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
                if (value.textSignature === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.textSignature);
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
                if (value.image === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                ToolImage_UEBACodec.instance.encode(ctx, value.image, buffer);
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
                if (value.details === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                ToolDetails_UEBACodec.instance.encode(ctx, value.details, buffer);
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
                if (value.structuredContent === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                ToolOutput_UEBACodec.instance.encode(ctx, value.structuredContent, buffer);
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
                if (value.usage === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                ToolUsage_UEBACodec.instance.encode(ctx, value.usage, buffer);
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
                if (value.isError === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeBool(buffer, value.isError);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([2, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.terminate === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeBool(buffer, value.terminate);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([2, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.text);
            if (value.textSignature === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.textSignature);
            }
            if (value.image === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                ToolImage_UEBACodec.instance.encode(ctx, value.image, writer);
            }
            if (value.details === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                ToolDetails_UEBACodec.instance.encode(ctx, value.details, writer);
            }
            if (value.structuredContent === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                ToolOutput_UEBACodec.instance.encode(ctx, value.structuredContent, writer);
            }
            if (value.usage === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                ToolUsage_UEBACodec.instance.encode(ctx, value.usage, writer);
            }
            if (value.isError === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeBool(writer, value.isError);
            }
            if (value.terminate === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeBool(writer, value.terminate);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ToolResult {
        if (this !== ToolResult_UEBACodec .lazyInstance.value) {
            return ToolResult_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 8);
        if (ctx.useIndices && indexCount !== 8) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const text = BinTools.readString(reader);
        const textSignature = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const image = (!BinTools.readBool(reader) ? undefined : ToolImage_UEBACodec.instance.decode(ctx, reader));
        const details = (!BinTools.readBool(reader) ? undefined : ToolDetails_UEBACodec.instance.decode(ctx, reader));
        const structuredContent = (!BinTools.readBool(reader) ? undefined : ToolOutput_UEBACodec.instance.decode(ctx, reader));
        const usage = (!BinTools.readBool(reader) ? undefined : ToolUsage_UEBACodec.instance.decode(ctx, reader));
        const isError = (!BinTools.readBool(reader) ? undefined : BinTools.readBool(reader));
        const terminate = (!BinTools.readBool(reader) ? undefined : BinTools.readBool(reader));
        return new ToolResult(
            text,
            textSignature,
            image,
            details,
            structuredContent,
            usage,
            isError,
            terminate,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolResult_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolResult_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/:#ToolResult'
    public baboonTypeIdentifier() {
        return ToolResult_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ToolResult_UEBACodec())
    public static get instance(): ToolResult_UEBACodec {
        return ToolResult_UEBACodec.lazyInstance.value
    }
}