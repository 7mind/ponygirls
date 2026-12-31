import {type BaboonAdtMemberMeta, type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {ToolImage, ToolImage_JsonCodec, ToolImage_UEBACodec} from './ToolImage.js'

export type ToolOutput = ToolOutput_ReadText | ToolOutput_ReadImage | ToolOutput_Bash

export const ToolOutput = {
    BaboonDomainVersion: '0.1.0',
    BaboonDomainIdentifier: 'rites.tools',
    BaboonTypeIdentifier: 'rites.tools/:#ToolOutput',
    BaboonSameInVersions: ["0.1.0"],
    BaboonForwardReadable: { "0.1.0": "identical" } as { readonly [version: string]: string },
    BaboonMinReaderVersions: { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" } as { readonly [tier: string]: string },
    BaboonAdtTypeIdentifier: 'rites.tools/:#ToolOutput',
    jsonCodec(): ToolOutput_JsonCodec {
        return ToolOutput_JsonCodec.instance
    },
    binCodec(): ToolOutput_UEBACodec {
        return ToolOutput_UEBACodec.instance
    }
} as const

export class ToolOutput_ReadText implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'rites.tools/[rites.tools/:#ToolOutput]#ReadText' as const;
    private readonly _text: string;

    constructor(text: string) {
        this._text = text
    }

    public get text(): string {
        return this._text;
    }

    public toJSON(): Record<string, unknown> {
        return {
            text: this._text
        };
    }

    public with(overrides: {text?: string}): ToolOutput_ReadText {
        return new ToolOutput_ReadText(
            'text' in overrides ? overrides.text! : this._text
        );
    }

    public static fromPlain(obj: {text: string}): ToolOutput_ReadText {
        return new ToolOutput_ReadText(
            obj.text
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolOutput_ReadText.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolOutput_ReadText.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/[rites.tools/:#ToolOutput]#ReadText'
    public baboonTypeIdentifier() {
        return ToolOutput_ReadText.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return ToolOutput_ReadText.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return ToolOutput_ReadText.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return ToolOutput_ReadText.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'rites.tools/:#ToolOutput'
    public baboonAdtTypeIdentifier() {
        return ToolOutput_ReadText.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): ToolOutput_ReadText_JsonCodec {
        return ToolOutput_ReadText_JsonCodec.instance
    }
    public static binCodec(): ToolOutput_ReadText_UEBACodec {
        return ToolOutput_ReadText_UEBACodec.instance
    }
}

export class ToolOutput_ReadText_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ToolOutput_ReadText): unknown {
        if (this !== ToolOutput_ReadText_JsonCodec.lazyInstance.value) {
          return ToolOutput_ReadText_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "text": value.text,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ToolOutput_ReadText {
        if (this !== ToolOutput_ReadText_JsonCodec .lazyInstance.value) {
            return ToolOutput_ReadText_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ToolOutput_ReadText (
            obj["text"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolOutput_ReadText_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolOutput_ReadText_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/[rites.tools/:#ToolOutput]#ReadText'
    public baboonTypeIdentifier() {
        return ToolOutput_ReadText_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'rites.tools/:#ToolOutput'
    public baboonAdtTypeIdentifier() {
        return ToolOutput_ReadText_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ToolOutput_ReadText_JsonCodec())
    public static get instance(): ToolOutput_ReadText_JsonCodec {
        return ToolOutput_ReadText_JsonCodec.lazyInstance.value
    }
}

export class ToolOutput_ReadText_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ToolOutput_ReadText, writer: BaboonBinWriter): void {
        if (this !== ToolOutput_ReadText_UEBACodec.lazyInstance.value) {
            ToolOutput_ReadText_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.text);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ToolOutput_ReadText {
        if (this !== ToolOutput_ReadText_UEBACodec .lazyInstance.value) {
            return ToolOutput_ReadText_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const text = BinTools.readString(reader);
        return new ToolOutput_ReadText(
            text,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolOutput_ReadText_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolOutput_ReadText_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/[rites.tools/:#ToolOutput]#ReadText'
    public baboonTypeIdentifier() {
        return ToolOutput_ReadText_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'rites.tools/:#ToolOutput'
    public baboonAdtTypeIdentifier() {
        return ToolOutput_ReadText_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ToolOutput_ReadText_UEBACodec())
    public static get instance(): ToolOutput_ReadText_UEBACodec {
        return ToolOutput_ReadText_UEBACodec.lazyInstance.value
    }
}

export class ToolOutput_ReadImage implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'rites.tools/[rites.tools/:#ToolOutput]#ReadImage' as const;
    private readonly _image: ToolImage;
    private readonly _note: string;

    constructor(image: ToolImage, note: string) {
        this._image = image
        this._note = note
    }

    public get image(): ToolImage {
        return this._image;
    }
    public get note(): string {
        return this._note;
    }

    public toJSON(): Record<string, unknown> {
        return {
            image: this._image,
            note: this._note
        };
    }

    public with(overrides: {image?: ToolImage; note?: string}): ToolOutput_ReadImage {
        return new ToolOutput_ReadImage(
            'image' in overrides ? overrides.image! : this._image,
            'note' in overrides ? overrides.note! : this._note
        );
    }

    public static fromPlain(obj: {image: ToolImage; note: string}): ToolOutput_ReadImage {
        return new ToolOutput_ReadImage(
            obj.image,
            obj.note
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolOutput_ReadImage.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolOutput_ReadImage.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/[rites.tools/:#ToolOutput]#ReadImage'
    public baboonTypeIdentifier() {
        return ToolOutput_ReadImage.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return ToolOutput_ReadImage.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return ToolOutput_ReadImage.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return ToolOutput_ReadImage.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'rites.tools/:#ToolOutput'
    public baboonAdtTypeIdentifier() {
        return ToolOutput_ReadImage.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): ToolOutput_ReadImage_JsonCodec {
        return ToolOutput_ReadImage_JsonCodec.instance
    }
    public static binCodec(): ToolOutput_ReadImage_UEBACodec {
        return ToolOutput_ReadImage_UEBACodec.instance
    }
}

export class ToolOutput_ReadImage_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ToolOutput_ReadImage): unknown {
        if (this !== ToolOutput_ReadImage_JsonCodec.lazyInstance.value) {
          return ToolOutput_ReadImage_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "image": ToolImage_JsonCodec.instance.encode(BaboonCodecContext.Default, value.image),
            "note": value.note,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ToolOutput_ReadImage {
        if (this !== ToolOutput_ReadImage_JsonCodec .lazyInstance.value) {
            return ToolOutput_ReadImage_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ToolOutput_ReadImage (
            ToolImage_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["image"]),
            obj["note"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolOutput_ReadImage_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolOutput_ReadImage_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/[rites.tools/:#ToolOutput]#ReadImage'
    public baboonTypeIdentifier() {
        return ToolOutput_ReadImage_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'rites.tools/:#ToolOutput'
    public baboonAdtTypeIdentifier() {
        return ToolOutput_ReadImage_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ToolOutput_ReadImage_JsonCodec())
    public static get instance(): ToolOutput_ReadImage_JsonCodec {
        return ToolOutput_ReadImage_JsonCodec.lazyInstance.value
    }
}

export class ToolOutput_ReadImage_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ToolOutput_ReadImage, writer: BaboonBinWriter): void {
        if (this !== ToolOutput_ReadImage_UEBACodec.lazyInstance.value) {
            ToolOutput_ReadImage_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                ToolImage_UEBACodec.instance.encode(ctx, value.image, buffer);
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
                BinTools.writeString(buffer, value.note);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            ToolImage_UEBACodec.instance.encode(ctx, value.image, writer);
            BinTools.writeString(writer, value.note);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ToolOutput_ReadImage {
        if (this !== ToolOutput_ReadImage_UEBACodec .lazyInstance.value) {
            return ToolOutput_ReadImage_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const image = ToolImage_UEBACodec.instance.decode(ctx, reader);
        const note = BinTools.readString(reader);
        return new ToolOutput_ReadImage(
            image,
            note,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolOutput_ReadImage_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolOutput_ReadImage_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/[rites.tools/:#ToolOutput]#ReadImage'
    public baboonTypeIdentifier() {
        return ToolOutput_ReadImage_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'rites.tools/:#ToolOutput'
    public baboonAdtTypeIdentifier() {
        return ToolOutput_ReadImage_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ToolOutput_ReadImage_UEBACodec())
    public static get instance(): ToolOutput_ReadImage_UEBACodec {
        return ToolOutput_ReadImage_UEBACodec.lazyInstance.value
    }
}

export class ToolOutput_Bash implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'rites.tools/[rites.tools/:#ToolOutput]#Bash' as const;
    private readonly _output: string;
    private readonly _truncated: boolean;
    private readonly _fullOutputPath: string | undefined;
    private readonly _fullOutputError: string | undefined;
    private readonly _exitCode: number;
    private readonly _wallTimeSeconds: number;

    constructor(output: string, truncated: boolean, fullOutputPath: string | undefined, fullOutputError: string | undefined, exitCode: number, wallTimeSeconds: number) {
        this._output = output
        this._truncated = truncated
        this._fullOutputPath = fullOutputPath
        this._fullOutputError = fullOutputError
        this._exitCode = exitCode
        this._wallTimeSeconds = wallTimeSeconds
    }

    public get output(): string {
        return this._output;
    }
    public get truncated(): boolean {
        return this._truncated;
    }
    public get fullOutputPath(): string | undefined {
        return this._fullOutputPath;
    }
    public get fullOutputError(): string | undefined {
        return this._fullOutputError;
    }
    public get exitCode(): number {
        return this._exitCode;
    }
    public get wallTimeSeconds(): number {
        return this._wallTimeSeconds;
    }

    public toJSON(): Record<string, unknown> {
        return {
            output: this._output,
            truncated: this._truncated,
            fullOutputPath: this._fullOutputPath !== undefined ? this._fullOutputPath : undefined,
            fullOutputError: this._fullOutputError !== undefined ? this._fullOutputError : undefined,
            exitCode: this._exitCode,
            wallTimeSeconds: this._wallTimeSeconds
        };
    }

    public with(overrides: {output?: string; truncated?: boolean; fullOutputPath?: string | undefined; fullOutputError?: string | undefined; exitCode?: number; wallTimeSeconds?: number}): ToolOutput_Bash {
        return new ToolOutput_Bash(
            'output' in overrides ? overrides.output! : this._output,
            'truncated' in overrides ? overrides.truncated! : this._truncated,
            'fullOutputPath' in overrides ? overrides.fullOutputPath! : this._fullOutputPath,
            'fullOutputError' in overrides ? overrides.fullOutputError! : this._fullOutputError,
            'exitCode' in overrides ? overrides.exitCode! : this._exitCode,
            'wallTimeSeconds' in overrides ? overrides.wallTimeSeconds! : this._wallTimeSeconds
        );
    }

    public static fromPlain(obj: {output: string; truncated: boolean; fullOutputPath: string | undefined; fullOutputError: string | undefined; exitCode: number; wallTimeSeconds: number}): ToolOutput_Bash {
        return new ToolOutput_Bash(
            obj.output,
            obj.truncated,
            obj.fullOutputPath,
            obj.fullOutputError,
            obj.exitCode,
            obj.wallTimeSeconds
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolOutput_Bash.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolOutput_Bash.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/[rites.tools/:#ToolOutput]#Bash'
    public baboonTypeIdentifier() {
        return ToolOutput_Bash.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return ToolOutput_Bash.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return ToolOutput_Bash.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return ToolOutput_Bash.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'rites.tools/:#ToolOutput'
    public baboonAdtTypeIdentifier() {
        return ToolOutput_Bash.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): ToolOutput_Bash_JsonCodec {
        return ToolOutput_Bash_JsonCodec.instance
    }
    public static binCodec(): ToolOutput_Bash_UEBACodec {
        return ToolOutput_Bash_UEBACodec.instance
    }
}

export class ToolOutput_Bash_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ToolOutput_Bash): unknown {
        if (this !== ToolOutput_Bash_JsonCodec.lazyInstance.value) {
          return ToolOutput_Bash_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "output": value.output,
            "truncated": value.truncated,
            "fullOutputPath": value.fullOutputPath === undefined ? null : value.fullOutputPath,
            "fullOutputError": value.fullOutputError === undefined ? null : value.fullOutputError,
            "exitCode": value.exitCode,
            "wallTimeSeconds": value.wallTimeSeconds,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ToolOutput_Bash {
        if (this !== ToolOutput_Bash_JsonCodec .lazyInstance.value) {
            return ToolOutput_Bash_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ToolOutput_Bash (
            obj["output"] as string,
            obj["truncated"] as boolean,
            obj["fullOutputPath"] === undefined || obj["fullOutputPath"] === null ? undefined : obj["fullOutputPath"] === undefined || obj["fullOutputPath"] === null ? undefined : obj["fullOutputPath"] as string,
            obj["fullOutputError"] === undefined || obj["fullOutputError"] === null ? undefined : obj["fullOutputError"] === undefined || obj["fullOutputError"] === null ? undefined : obj["fullOutputError"] as string,
            obj["exitCode"] as number,
            obj["wallTimeSeconds"] as number,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolOutput_Bash_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolOutput_Bash_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/[rites.tools/:#ToolOutput]#Bash'
    public baboonTypeIdentifier() {
        return ToolOutput_Bash_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'rites.tools/:#ToolOutput'
    public baboonAdtTypeIdentifier() {
        return ToolOutput_Bash_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ToolOutput_Bash_JsonCodec())
    public static get instance(): ToolOutput_Bash_JsonCodec {
        return ToolOutput_Bash_JsonCodec.lazyInstance.value
    }
}

export class ToolOutput_Bash_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ToolOutput_Bash, writer: BaboonBinWriter): void {
        if (this !== ToolOutput_Bash_UEBACodec.lazyInstance.value) {
            ToolOutput_Bash_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.output);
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
                if (value.fullOutputPath === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.fullOutputPath);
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
                if (value.fullOutputError === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.fullOutputError);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeF64(buffer, value.exitCode);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeF64(buffer, value.wallTimeSeconds);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.output);
            BinTools.writeBool(writer, value.truncated);
            if (value.fullOutputPath === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.fullOutputPath);
            }
            if (value.fullOutputError === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.fullOutputError);
            }
            BinTools.writeF64(writer, value.exitCode);
            BinTools.writeF64(writer, value.wallTimeSeconds);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ToolOutput_Bash {
        if (this !== ToolOutput_Bash_UEBACodec .lazyInstance.value) {
            return ToolOutput_Bash_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const output = BinTools.readString(reader);
        const truncated = BinTools.readBool(reader);
        const fullOutputPath = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const fullOutputError = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const exitCode = BinTools.readF64(reader);
        const wallTimeSeconds = BinTools.readF64(reader);
        return new ToolOutput_Bash(
            output,
            truncated,
            fullOutputPath,
            fullOutputError,
            exitCode,
            wallTimeSeconds,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolOutput_Bash_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolOutput_Bash_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/[rites.tools/:#ToolOutput]#Bash'
    public baboonTypeIdentifier() {
        return ToolOutput_Bash_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'rites.tools/:#ToolOutput'
    public baboonAdtTypeIdentifier() {
        return ToolOutput_Bash_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ToolOutput_Bash_UEBACodec())
    public static get instance(): ToolOutput_Bash_UEBACodec {
        return ToolOutput_Bash_UEBACodec.lazyInstance.value
    }
}


export class ToolOutput_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ToolOutput): unknown {
        if (this !== ToolOutput_JsonCodec.lazyInstance.value) {
          return ToolOutput_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        if (value instanceof ToolOutput_ReadText) {
                return { "ReadText": ToolOutput_ReadText_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof ToolOutput_ReadImage) {
                return { "ReadImage": ToolOutput_ReadImage_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof ToolOutput_Bash) {
                return { "Bash": ToolOutput_Bash_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
        throw new Error("Unhandled ADT branch: " + (value as {constructor?: {name?: string}}).constructor?.name);
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ToolOutput {
        if (this !== ToolOutput_JsonCodec .lazyInstance.value) {
            return ToolOutput_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        const key = Object.keys(obj)[0];
        switch (key) {
            case "ReadText": return ToolOutput_ReadText_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "ReadImage": return ToolOutput_ReadImage_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Bash": return ToolOutput_Bash_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
            default: throw new Error("Unknown ADT branch: " + key);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolOutput_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolOutput_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/:#ToolOutput'
    public baboonTypeIdentifier() {
        return ToolOutput_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'rites.tools/:#ToolOutput'
    public baboonAdtTypeIdentifier() {
        return ToolOutput_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ToolOutput_JsonCodec())
    public static get instance(): ToolOutput_JsonCodec {
        return ToolOutput_JsonCodec.lazyInstance.value
    }
}

export class ToolOutput_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ToolOutput, writer: BaboonBinWriter): void {
        if (this !== ToolOutput_UEBACodec.lazyInstance.value) {
            ToolOutput_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (value instanceof ToolOutput_ReadText) {
                BinTools.writeByte(writer, 0);
                ToolOutput_ReadText_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof ToolOutput_ReadImage) {
                BinTools.writeByte(writer, 1);
                ToolOutput_ReadImage_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof ToolOutput_Bash) {
                BinTools.writeByte(writer, 2);
                ToolOutput_Bash_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
        throw new Error("Unhandled ADT branch: " + (value as {constructor?: {name?: string}}).constructor?.name);
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ToolOutput {
        if (this !== ToolOutput_UEBACodec .lazyInstance.value) {
            return ToolOutput_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return ToolOutput_ReadText_UEBACodec.instance.decode(ctx, reader)
                case 1: return ToolOutput_ReadImage_UEBACodec.instance.decode(ctx, reader)
                case 2: return ToolOutput_Bash_UEBACodec.instance.decode(ctx, reader)
            default: throw new Error("Unknown ADT branch tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolOutput_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolOutput_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/:#ToolOutput'
    public baboonTypeIdentifier() {
        return ToolOutput_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'rites.tools/:#ToolOutput'
    public baboonAdtTypeIdentifier() {
        return ToolOutput_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ToolOutput_UEBACodec())
    public static get instance(): ToolOutput_UEBACodec {
        return ToolOutput_UEBACodec.lazyInstance.value
    }
}