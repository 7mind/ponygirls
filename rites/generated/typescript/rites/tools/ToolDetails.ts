import {type BaboonAdtMemberMeta, type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {Truncation, Truncation_JsonCodec, Truncation_UEBACodec} from './Truncation.js'

export type ToolDetails = ToolDetails_Read | ToolDetails_Bash | ToolDetails_Edit | ToolDetails_Grep | ToolDetails_Find | ToolDetails_Ls

export const ToolDetails = {
    BaboonDomainVersion: '0.1.0',
    BaboonDomainIdentifier: 'rites.tools',
    BaboonTypeIdentifier: 'rites.tools/:#ToolDetails',
    BaboonSameInVersions: ["0.1.0"],
    BaboonForwardReadable: { "0.1.0": "identical" } as { readonly [version: string]: string },
    BaboonMinReaderVersions: { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" } as { readonly [tier: string]: string },
    BaboonAdtTypeIdentifier: 'rites.tools/:#ToolDetails',
    jsonCodec(): ToolDetails_JsonCodec {
        return ToolDetails_JsonCodec.instance
    },
    binCodec(): ToolDetails_UEBACodec {
        return ToolDetails_UEBACodec.instance
    }
} as const

export class ToolDetails_Read implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'rites.tools/[rites.tools/:#ToolDetails]#Read' as const;
    private readonly _truncation: Truncation | undefined;
    private readonly _imageUnsupportedByModel: string | undefined;

    constructor(truncation: Truncation | undefined, imageUnsupportedByModel: string | undefined) {
        this._truncation = truncation
        this._imageUnsupportedByModel = imageUnsupportedByModel
    }

    public get truncation(): Truncation | undefined {
        return this._truncation;
    }
    public get imageUnsupportedByModel(): string | undefined {
        return this._imageUnsupportedByModel;
    }

    public toJSON(): Record<string, unknown> {
        return {
            truncation: this._truncation !== undefined ? this._truncation : undefined,
            imageUnsupportedByModel: this._imageUnsupportedByModel !== undefined ? this._imageUnsupportedByModel : undefined
        };
    }

    public with(overrides: {truncation?: Truncation | undefined; imageUnsupportedByModel?: string | undefined}): ToolDetails_Read {
        return new ToolDetails_Read(
            'truncation' in overrides ? overrides.truncation! : this._truncation,
            'imageUnsupportedByModel' in overrides ? overrides.imageUnsupportedByModel! : this._imageUnsupportedByModel
        );
    }

    public static fromPlain(obj: {truncation: Truncation | undefined; imageUnsupportedByModel: string | undefined}): ToolDetails_Read {
        return new ToolDetails_Read(
            obj.truncation,
            obj.imageUnsupportedByModel
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolDetails_Read.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolDetails_Read.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/[rites.tools/:#ToolDetails]#Read'
    public baboonTypeIdentifier() {
        return ToolDetails_Read.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return ToolDetails_Read.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return ToolDetails_Read.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return ToolDetails_Read.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'rites.tools/:#ToolDetails'
    public baboonAdtTypeIdentifier() {
        return ToolDetails_Read.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): ToolDetails_Read_JsonCodec {
        return ToolDetails_Read_JsonCodec.instance
    }
    public static binCodec(): ToolDetails_Read_UEBACodec {
        return ToolDetails_Read_UEBACodec.instance
    }
}

export class ToolDetails_Read_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ToolDetails_Read): unknown {
        if (this !== ToolDetails_Read_JsonCodec.lazyInstance.value) {
          return ToolDetails_Read_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "truncation": value.truncation === undefined ? null : Truncation_JsonCodec.instance.encode(BaboonCodecContext.Default, value.truncation),
            "imageUnsupportedByModel": value.imageUnsupportedByModel === undefined ? null : value.imageUnsupportedByModel,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ToolDetails_Read {
        if (this !== ToolDetails_Read_JsonCodec .lazyInstance.value) {
            return ToolDetails_Read_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ToolDetails_Read (
            obj["truncation"] === undefined || obj["truncation"] === null ? undefined : obj["truncation"] === undefined || obj["truncation"] === null ? undefined : Truncation_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["truncation"]),
            obj["imageUnsupportedByModel"] === undefined || obj["imageUnsupportedByModel"] === null ? undefined : obj["imageUnsupportedByModel"] === undefined || obj["imageUnsupportedByModel"] === null ? undefined : obj["imageUnsupportedByModel"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolDetails_Read_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolDetails_Read_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/[rites.tools/:#ToolDetails]#Read'
    public baboonTypeIdentifier() {
        return ToolDetails_Read_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'rites.tools/:#ToolDetails'
    public baboonAdtTypeIdentifier() {
        return ToolDetails_Read_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ToolDetails_Read_JsonCodec())
    public static get instance(): ToolDetails_Read_JsonCodec {
        return ToolDetails_Read_JsonCodec.lazyInstance.value
    }
}

export class ToolDetails_Read_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ToolDetails_Read, writer: BaboonBinWriter): void {
        if (this !== ToolDetails_Read_UEBACodec.lazyInstance.value) {
            ToolDetails_Read_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.truncation === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                Truncation_UEBACodec.instance.encode(ctx, value.truncation, buffer);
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
                if (value.imageUnsupportedByModel === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.imageUnsupportedByModel);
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
            if (value.truncation === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                Truncation_UEBACodec.instance.encode(ctx, value.truncation, writer);
            }
            if (value.imageUnsupportedByModel === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.imageUnsupportedByModel);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ToolDetails_Read {
        if (this !== ToolDetails_Read_UEBACodec .lazyInstance.value) {
            return ToolDetails_Read_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const truncation = (!BinTools.readBool(reader) ? undefined : Truncation_UEBACodec.instance.decode(ctx, reader));
        const imageUnsupportedByModel = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        return new ToolDetails_Read(
            truncation,
            imageUnsupportedByModel,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolDetails_Read_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolDetails_Read_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/[rites.tools/:#ToolDetails]#Read'
    public baboonTypeIdentifier() {
        return ToolDetails_Read_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'rites.tools/:#ToolDetails'
    public baboonAdtTypeIdentifier() {
        return ToolDetails_Read_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ToolDetails_Read_UEBACodec())
    public static get instance(): ToolDetails_Read_UEBACodec {
        return ToolDetails_Read_UEBACodec.lazyInstance.value
    }
}

export class ToolDetails_Bash implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'rites.tools/[rites.tools/:#ToolDetails]#Bash' as const;
    private readonly _truncation: Truncation | undefined;
    private readonly _fullOutputPath: string | undefined;
    private readonly _fullOutputError: string | undefined;

    constructor(truncation: Truncation | undefined, fullOutputPath: string | undefined, fullOutputError: string | undefined) {
        this._truncation = truncation
        this._fullOutputPath = fullOutputPath
        this._fullOutputError = fullOutputError
    }

    public get truncation(): Truncation | undefined {
        return this._truncation;
    }
    public get fullOutputPath(): string | undefined {
        return this._fullOutputPath;
    }
    public get fullOutputError(): string | undefined {
        return this._fullOutputError;
    }

    public toJSON(): Record<string, unknown> {
        return {
            truncation: this._truncation !== undefined ? this._truncation : undefined,
            fullOutputPath: this._fullOutputPath !== undefined ? this._fullOutputPath : undefined,
            fullOutputError: this._fullOutputError !== undefined ? this._fullOutputError : undefined
        };
    }

    public with(overrides: {truncation?: Truncation | undefined; fullOutputPath?: string | undefined; fullOutputError?: string | undefined}): ToolDetails_Bash {
        return new ToolDetails_Bash(
            'truncation' in overrides ? overrides.truncation! : this._truncation,
            'fullOutputPath' in overrides ? overrides.fullOutputPath! : this._fullOutputPath,
            'fullOutputError' in overrides ? overrides.fullOutputError! : this._fullOutputError
        );
    }

    public static fromPlain(obj: {truncation: Truncation | undefined; fullOutputPath: string | undefined; fullOutputError: string | undefined}): ToolDetails_Bash {
        return new ToolDetails_Bash(
            obj.truncation,
            obj.fullOutputPath,
            obj.fullOutputError
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolDetails_Bash.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolDetails_Bash.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/[rites.tools/:#ToolDetails]#Bash'
    public baboonTypeIdentifier() {
        return ToolDetails_Bash.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return ToolDetails_Bash.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return ToolDetails_Bash.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return ToolDetails_Bash.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'rites.tools/:#ToolDetails'
    public baboonAdtTypeIdentifier() {
        return ToolDetails_Bash.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): ToolDetails_Bash_JsonCodec {
        return ToolDetails_Bash_JsonCodec.instance
    }
    public static binCodec(): ToolDetails_Bash_UEBACodec {
        return ToolDetails_Bash_UEBACodec.instance
    }
}

export class ToolDetails_Bash_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ToolDetails_Bash): unknown {
        if (this !== ToolDetails_Bash_JsonCodec.lazyInstance.value) {
          return ToolDetails_Bash_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "truncation": value.truncation === undefined ? null : Truncation_JsonCodec.instance.encode(BaboonCodecContext.Default, value.truncation),
            "fullOutputPath": value.fullOutputPath === undefined ? null : value.fullOutputPath,
            "fullOutputError": value.fullOutputError === undefined ? null : value.fullOutputError,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ToolDetails_Bash {
        if (this !== ToolDetails_Bash_JsonCodec .lazyInstance.value) {
            return ToolDetails_Bash_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ToolDetails_Bash (
            obj["truncation"] === undefined || obj["truncation"] === null ? undefined : obj["truncation"] === undefined || obj["truncation"] === null ? undefined : Truncation_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["truncation"]),
            obj["fullOutputPath"] === undefined || obj["fullOutputPath"] === null ? undefined : obj["fullOutputPath"] === undefined || obj["fullOutputPath"] === null ? undefined : obj["fullOutputPath"] as string,
            obj["fullOutputError"] === undefined || obj["fullOutputError"] === null ? undefined : obj["fullOutputError"] === undefined || obj["fullOutputError"] === null ? undefined : obj["fullOutputError"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolDetails_Bash_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolDetails_Bash_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/[rites.tools/:#ToolDetails]#Bash'
    public baboonTypeIdentifier() {
        return ToolDetails_Bash_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'rites.tools/:#ToolDetails'
    public baboonAdtTypeIdentifier() {
        return ToolDetails_Bash_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ToolDetails_Bash_JsonCodec())
    public static get instance(): ToolDetails_Bash_JsonCodec {
        return ToolDetails_Bash_JsonCodec.lazyInstance.value
    }
}

export class ToolDetails_Bash_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ToolDetails_Bash, writer: BaboonBinWriter): void {
        if (this !== ToolDetails_Bash_UEBACodec.lazyInstance.value) {
            ToolDetails_Bash_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.truncation === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                Truncation_UEBACodec.instance.encode(ctx, value.truncation, buffer);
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
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            if (value.truncation === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                Truncation_UEBACodec.instance.encode(ctx, value.truncation, writer);
            }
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
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ToolDetails_Bash {
        if (this !== ToolDetails_Bash_UEBACodec .lazyInstance.value) {
            return ToolDetails_Bash_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const truncation = (!BinTools.readBool(reader) ? undefined : Truncation_UEBACodec.instance.decode(ctx, reader));
        const fullOutputPath = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const fullOutputError = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        return new ToolDetails_Bash(
            truncation,
            fullOutputPath,
            fullOutputError,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolDetails_Bash_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolDetails_Bash_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/[rites.tools/:#ToolDetails]#Bash'
    public baboonTypeIdentifier() {
        return ToolDetails_Bash_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'rites.tools/:#ToolDetails'
    public baboonAdtTypeIdentifier() {
        return ToolDetails_Bash_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ToolDetails_Bash_UEBACodec())
    public static get instance(): ToolDetails_Bash_UEBACodec {
        return ToolDetails_Bash_UEBACodec.lazyInstance.value
    }
}

export class ToolDetails_Edit implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'rites.tools/[rites.tools/:#ToolDetails]#Edit' as const;
    private readonly _diff: string;
    private readonly _patch: string;
    private readonly _firstChangedLine: number | undefined;

    constructor(diff: string, patch: string, firstChangedLine: number | undefined) {
        this._diff = diff
        this._patch = patch
        this._firstChangedLine = firstChangedLine
    }

    public get diff(): string {
        return this._diff;
    }
    public get patch(): string {
        return this._patch;
    }
    public get firstChangedLine(): number | undefined {
        return this._firstChangedLine;
    }

    public toJSON(): Record<string, unknown> {
        return {
            diff: this._diff,
            patch: this._patch,
            firstChangedLine: this._firstChangedLine !== undefined ? this._firstChangedLine : undefined
        };
    }

    public with(overrides: {diff?: string; patch?: string; firstChangedLine?: number | undefined}): ToolDetails_Edit {
        return new ToolDetails_Edit(
            'diff' in overrides ? overrides.diff! : this._diff,
            'patch' in overrides ? overrides.patch! : this._patch,
            'firstChangedLine' in overrides ? overrides.firstChangedLine! : this._firstChangedLine
        );
    }

    public static fromPlain(obj: {diff: string; patch: string; firstChangedLine: number | undefined}): ToolDetails_Edit {
        return new ToolDetails_Edit(
            obj.diff,
            obj.patch,
            obj.firstChangedLine
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolDetails_Edit.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolDetails_Edit.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/[rites.tools/:#ToolDetails]#Edit'
    public baboonTypeIdentifier() {
        return ToolDetails_Edit.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return ToolDetails_Edit.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return ToolDetails_Edit.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return ToolDetails_Edit.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'rites.tools/:#ToolDetails'
    public baboonAdtTypeIdentifier() {
        return ToolDetails_Edit.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): ToolDetails_Edit_JsonCodec {
        return ToolDetails_Edit_JsonCodec.instance
    }
    public static binCodec(): ToolDetails_Edit_UEBACodec {
        return ToolDetails_Edit_UEBACodec.instance
    }
}

export class ToolDetails_Edit_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ToolDetails_Edit): unknown {
        if (this !== ToolDetails_Edit_JsonCodec.lazyInstance.value) {
          return ToolDetails_Edit_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "diff": value.diff,
            "patch": value.patch,
            "firstChangedLine": value.firstChangedLine === undefined ? null : value.firstChangedLine,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ToolDetails_Edit {
        if (this !== ToolDetails_Edit_JsonCodec .lazyInstance.value) {
            return ToolDetails_Edit_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ToolDetails_Edit (
            obj["diff"] as string,
            obj["patch"] as string,
            obj["firstChangedLine"] === undefined || obj["firstChangedLine"] === null ? undefined : obj["firstChangedLine"] === undefined || obj["firstChangedLine"] === null ? undefined : obj["firstChangedLine"] as number,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolDetails_Edit_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolDetails_Edit_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/[rites.tools/:#ToolDetails]#Edit'
    public baboonTypeIdentifier() {
        return ToolDetails_Edit_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'rites.tools/:#ToolDetails'
    public baboonAdtTypeIdentifier() {
        return ToolDetails_Edit_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ToolDetails_Edit_JsonCodec())
    public static get instance(): ToolDetails_Edit_JsonCodec {
        return ToolDetails_Edit_JsonCodec.lazyInstance.value
    }
}

export class ToolDetails_Edit_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ToolDetails_Edit, writer: BaboonBinWriter): void {
        if (this !== ToolDetails_Edit_UEBACodec.lazyInstance.value) {
            ToolDetails_Edit_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.diff);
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
                BinTools.writeString(buffer, value.patch);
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
                if (value.firstChangedLine === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeF64(buffer, value.firstChangedLine);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([9, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.diff);
            BinTools.writeString(writer, value.patch);
            if (value.firstChangedLine === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeF64(writer, value.firstChangedLine);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ToolDetails_Edit {
        if (this !== ToolDetails_Edit_UEBACodec .lazyInstance.value) {
            return ToolDetails_Edit_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const diff = BinTools.readString(reader);
        const patch = BinTools.readString(reader);
        const firstChangedLine = (!BinTools.readBool(reader) ? undefined : BinTools.readF64(reader));
        return new ToolDetails_Edit(
            diff,
            patch,
            firstChangedLine,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolDetails_Edit_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolDetails_Edit_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/[rites.tools/:#ToolDetails]#Edit'
    public baboonTypeIdentifier() {
        return ToolDetails_Edit_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'rites.tools/:#ToolDetails'
    public baboonAdtTypeIdentifier() {
        return ToolDetails_Edit_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ToolDetails_Edit_UEBACodec())
    public static get instance(): ToolDetails_Edit_UEBACodec {
        return ToolDetails_Edit_UEBACodec.lazyInstance.value
    }
}

export class ToolDetails_Grep implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'rites.tools/[rites.tools/:#ToolDetails]#Grep' as const;
    private readonly _truncation: Truncation | undefined;
    private readonly _matchLimitReached: number | undefined;
    private readonly _linesTruncated: boolean | undefined;

    constructor(truncation: Truncation | undefined, matchLimitReached: number | undefined, linesTruncated: boolean | undefined) {
        this._truncation = truncation
        this._matchLimitReached = matchLimitReached
        this._linesTruncated = linesTruncated
    }

    public get truncation(): Truncation | undefined {
        return this._truncation;
    }
    public get matchLimitReached(): number | undefined {
        return this._matchLimitReached;
    }
    public get linesTruncated(): boolean | undefined {
        return this._linesTruncated;
    }

    public toJSON(): Record<string, unknown> {
        return {
            truncation: this._truncation !== undefined ? this._truncation : undefined,
            matchLimitReached: this._matchLimitReached !== undefined ? this._matchLimitReached : undefined,
            linesTruncated: this._linesTruncated !== undefined ? this._linesTruncated : undefined
        };
    }

    public with(overrides: {truncation?: Truncation | undefined; matchLimitReached?: number | undefined; linesTruncated?: boolean | undefined}): ToolDetails_Grep {
        return new ToolDetails_Grep(
            'truncation' in overrides ? overrides.truncation! : this._truncation,
            'matchLimitReached' in overrides ? overrides.matchLimitReached! : this._matchLimitReached,
            'linesTruncated' in overrides ? overrides.linesTruncated! : this._linesTruncated
        );
    }

    public static fromPlain(obj: {truncation: Truncation | undefined; matchLimitReached: number | undefined; linesTruncated: boolean | undefined}): ToolDetails_Grep {
        return new ToolDetails_Grep(
            obj.truncation,
            obj.matchLimitReached,
            obj.linesTruncated
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolDetails_Grep.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolDetails_Grep.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/[rites.tools/:#ToolDetails]#Grep'
    public baboonTypeIdentifier() {
        return ToolDetails_Grep.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return ToolDetails_Grep.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return ToolDetails_Grep.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return ToolDetails_Grep.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'rites.tools/:#ToolDetails'
    public baboonAdtTypeIdentifier() {
        return ToolDetails_Grep.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): ToolDetails_Grep_JsonCodec {
        return ToolDetails_Grep_JsonCodec.instance
    }
    public static binCodec(): ToolDetails_Grep_UEBACodec {
        return ToolDetails_Grep_UEBACodec.instance
    }
}

export class ToolDetails_Grep_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ToolDetails_Grep): unknown {
        if (this !== ToolDetails_Grep_JsonCodec.lazyInstance.value) {
          return ToolDetails_Grep_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "truncation": value.truncation === undefined ? null : Truncation_JsonCodec.instance.encode(BaboonCodecContext.Default, value.truncation),
            "matchLimitReached": value.matchLimitReached === undefined ? null : value.matchLimitReached,
            "linesTruncated": value.linesTruncated === undefined ? null : value.linesTruncated,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ToolDetails_Grep {
        if (this !== ToolDetails_Grep_JsonCodec .lazyInstance.value) {
            return ToolDetails_Grep_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ToolDetails_Grep (
            obj["truncation"] === undefined || obj["truncation"] === null ? undefined : obj["truncation"] === undefined || obj["truncation"] === null ? undefined : Truncation_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["truncation"]),
            obj["matchLimitReached"] === undefined || obj["matchLimitReached"] === null ? undefined : obj["matchLimitReached"] === undefined || obj["matchLimitReached"] === null ? undefined : obj["matchLimitReached"] as number,
            obj["linesTruncated"] === undefined || obj["linesTruncated"] === null ? undefined : obj["linesTruncated"] === undefined || obj["linesTruncated"] === null ? undefined : obj["linesTruncated"] as boolean,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolDetails_Grep_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolDetails_Grep_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/[rites.tools/:#ToolDetails]#Grep'
    public baboonTypeIdentifier() {
        return ToolDetails_Grep_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'rites.tools/:#ToolDetails'
    public baboonAdtTypeIdentifier() {
        return ToolDetails_Grep_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ToolDetails_Grep_JsonCodec())
    public static get instance(): ToolDetails_Grep_JsonCodec {
        return ToolDetails_Grep_JsonCodec.lazyInstance.value
    }
}

export class ToolDetails_Grep_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ToolDetails_Grep, writer: BaboonBinWriter): void {
        if (this !== ToolDetails_Grep_UEBACodec.lazyInstance.value) {
            ToolDetails_Grep_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.truncation === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                Truncation_UEBACodec.instance.encode(ctx, value.truncation, buffer);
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
                if (value.matchLimitReached === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeF64(buffer, value.matchLimitReached);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([9, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.linesTruncated === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeBool(buffer, value.linesTruncated);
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
            if (value.truncation === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                Truncation_UEBACodec.instance.encode(ctx, value.truncation, writer);
            }
            if (value.matchLimitReached === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeF64(writer, value.matchLimitReached);
            }
            if (value.linesTruncated === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeBool(writer, value.linesTruncated);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ToolDetails_Grep {
        if (this !== ToolDetails_Grep_UEBACodec .lazyInstance.value) {
            return ToolDetails_Grep_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const truncation = (!BinTools.readBool(reader) ? undefined : Truncation_UEBACodec.instance.decode(ctx, reader));
        const matchLimitReached = (!BinTools.readBool(reader) ? undefined : BinTools.readF64(reader));
        const linesTruncated = (!BinTools.readBool(reader) ? undefined : BinTools.readBool(reader));
        return new ToolDetails_Grep(
            truncation,
            matchLimitReached,
            linesTruncated,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolDetails_Grep_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolDetails_Grep_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/[rites.tools/:#ToolDetails]#Grep'
    public baboonTypeIdentifier() {
        return ToolDetails_Grep_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'rites.tools/:#ToolDetails'
    public baboonAdtTypeIdentifier() {
        return ToolDetails_Grep_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ToolDetails_Grep_UEBACodec())
    public static get instance(): ToolDetails_Grep_UEBACodec {
        return ToolDetails_Grep_UEBACodec.lazyInstance.value
    }
}

export class ToolDetails_Find implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'rites.tools/[rites.tools/:#ToolDetails]#Find' as const;
    private readonly _truncation: Truncation | undefined;
    private readonly _resultLimitReached: number | undefined;

    constructor(truncation: Truncation | undefined, resultLimitReached: number | undefined) {
        this._truncation = truncation
        this._resultLimitReached = resultLimitReached
    }

    public get truncation(): Truncation | undefined {
        return this._truncation;
    }
    public get resultLimitReached(): number | undefined {
        return this._resultLimitReached;
    }

    public toJSON(): Record<string, unknown> {
        return {
            truncation: this._truncation !== undefined ? this._truncation : undefined,
            resultLimitReached: this._resultLimitReached !== undefined ? this._resultLimitReached : undefined
        };
    }

    public with(overrides: {truncation?: Truncation | undefined; resultLimitReached?: number | undefined}): ToolDetails_Find {
        return new ToolDetails_Find(
            'truncation' in overrides ? overrides.truncation! : this._truncation,
            'resultLimitReached' in overrides ? overrides.resultLimitReached! : this._resultLimitReached
        );
    }

    public static fromPlain(obj: {truncation: Truncation | undefined; resultLimitReached: number | undefined}): ToolDetails_Find {
        return new ToolDetails_Find(
            obj.truncation,
            obj.resultLimitReached
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolDetails_Find.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolDetails_Find.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/[rites.tools/:#ToolDetails]#Find'
    public baboonTypeIdentifier() {
        return ToolDetails_Find.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return ToolDetails_Find.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return ToolDetails_Find.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return ToolDetails_Find.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'rites.tools/:#ToolDetails'
    public baboonAdtTypeIdentifier() {
        return ToolDetails_Find.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): ToolDetails_Find_JsonCodec {
        return ToolDetails_Find_JsonCodec.instance
    }
    public static binCodec(): ToolDetails_Find_UEBACodec {
        return ToolDetails_Find_UEBACodec.instance
    }
}

export class ToolDetails_Find_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ToolDetails_Find): unknown {
        if (this !== ToolDetails_Find_JsonCodec.lazyInstance.value) {
          return ToolDetails_Find_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "truncation": value.truncation === undefined ? null : Truncation_JsonCodec.instance.encode(BaboonCodecContext.Default, value.truncation),
            "resultLimitReached": value.resultLimitReached === undefined ? null : value.resultLimitReached,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ToolDetails_Find {
        if (this !== ToolDetails_Find_JsonCodec .lazyInstance.value) {
            return ToolDetails_Find_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ToolDetails_Find (
            obj["truncation"] === undefined || obj["truncation"] === null ? undefined : obj["truncation"] === undefined || obj["truncation"] === null ? undefined : Truncation_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["truncation"]),
            obj["resultLimitReached"] === undefined || obj["resultLimitReached"] === null ? undefined : obj["resultLimitReached"] === undefined || obj["resultLimitReached"] === null ? undefined : obj["resultLimitReached"] as number,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolDetails_Find_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolDetails_Find_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/[rites.tools/:#ToolDetails]#Find'
    public baboonTypeIdentifier() {
        return ToolDetails_Find_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'rites.tools/:#ToolDetails'
    public baboonAdtTypeIdentifier() {
        return ToolDetails_Find_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ToolDetails_Find_JsonCodec())
    public static get instance(): ToolDetails_Find_JsonCodec {
        return ToolDetails_Find_JsonCodec.lazyInstance.value
    }
}

export class ToolDetails_Find_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ToolDetails_Find, writer: BaboonBinWriter): void {
        if (this !== ToolDetails_Find_UEBACodec.lazyInstance.value) {
            ToolDetails_Find_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.truncation === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                Truncation_UEBACodec.instance.encode(ctx, value.truncation, buffer);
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
                if (value.resultLimitReached === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeF64(buffer, value.resultLimitReached);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([9, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            if (value.truncation === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                Truncation_UEBACodec.instance.encode(ctx, value.truncation, writer);
            }
            if (value.resultLimitReached === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeF64(writer, value.resultLimitReached);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ToolDetails_Find {
        if (this !== ToolDetails_Find_UEBACodec .lazyInstance.value) {
            return ToolDetails_Find_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const truncation = (!BinTools.readBool(reader) ? undefined : Truncation_UEBACodec.instance.decode(ctx, reader));
        const resultLimitReached = (!BinTools.readBool(reader) ? undefined : BinTools.readF64(reader));
        return new ToolDetails_Find(
            truncation,
            resultLimitReached,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolDetails_Find_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolDetails_Find_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/[rites.tools/:#ToolDetails]#Find'
    public baboonTypeIdentifier() {
        return ToolDetails_Find_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'rites.tools/:#ToolDetails'
    public baboonAdtTypeIdentifier() {
        return ToolDetails_Find_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ToolDetails_Find_UEBACodec())
    public static get instance(): ToolDetails_Find_UEBACodec {
        return ToolDetails_Find_UEBACodec.lazyInstance.value
    }
}

export class ToolDetails_Ls implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'rites.tools/[rites.tools/:#ToolDetails]#Ls' as const;
    private readonly _truncation: Truncation | undefined;
    private readonly _entryLimitReached: number | undefined;

    constructor(truncation: Truncation | undefined, entryLimitReached: number | undefined) {
        this._truncation = truncation
        this._entryLimitReached = entryLimitReached
    }

    public get truncation(): Truncation | undefined {
        return this._truncation;
    }
    public get entryLimitReached(): number | undefined {
        return this._entryLimitReached;
    }

    public toJSON(): Record<string, unknown> {
        return {
            truncation: this._truncation !== undefined ? this._truncation : undefined,
            entryLimitReached: this._entryLimitReached !== undefined ? this._entryLimitReached : undefined
        };
    }

    public with(overrides: {truncation?: Truncation | undefined; entryLimitReached?: number | undefined}): ToolDetails_Ls {
        return new ToolDetails_Ls(
            'truncation' in overrides ? overrides.truncation! : this._truncation,
            'entryLimitReached' in overrides ? overrides.entryLimitReached! : this._entryLimitReached
        );
    }

    public static fromPlain(obj: {truncation: Truncation | undefined; entryLimitReached: number | undefined}): ToolDetails_Ls {
        return new ToolDetails_Ls(
            obj.truncation,
            obj.entryLimitReached
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolDetails_Ls.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolDetails_Ls.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/[rites.tools/:#ToolDetails]#Ls'
    public baboonTypeIdentifier() {
        return ToolDetails_Ls.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return ToolDetails_Ls.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return ToolDetails_Ls.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return ToolDetails_Ls.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'rites.tools/:#ToolDetails'
    public baboonAdtTypeIdentifier() {
        return ToolDetails_Ls.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): ToolDetails_Ls_JsonCodec {
        return ToolDetails_Ls_JsonCodec.instance
    }
    public static binCodec(): ToolDetails_Ls_UEBACodec {
        return ToolDetails_Ls_UEBACodec.instance
    }
}

export class ToolDetails_Ls_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ToolDetails_Ls): unknown {
        if (this !== ToolDetails_Ls_JsonCodec.lazyInstance.value) {
          return ToolDetails_Ls_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "truncation": value.truncation === undefined ? null : Truncation_JsonCodec.instance.encode(BaboonCodecContext.Default, value.truncation),
            "entryLimitReached": value.entryLimitReached === undefined ? null : value.entryLimitReached,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ToolDetails_Ls {
        if (this !== ToolDetails_Ls_JsonCodec .lazyInstance.value) {
            return ToolDetails_Ls_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ToolDetails_Ls (
            obj["truncation"] === undefined || obj["truncation"] === null ? undefined : obj["truncation"] === undefined || obj["truncation"] === null ? undefined : Truncation_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["truncation"]),
            obj["entryLimitReached"] === undefined || obj["entryLimitReached"] === null ? undefined : obj["entryLimitReached"] === undefined || obj["entryLimitReached"] === null ? undefined : obj["entryLimitReached"] as number,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolDetails_Ls_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolDetails_Ls_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/[rites.tools/:#ToolDetails]#Ls'
    public baboonTypeIdentifier() {
        return ToolDetails_Ls_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'rites.tools/:#ToolDetails'
    public baboonAdtTypeIdentifier() {
        return ToolDetails_Ls_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ToolDetails_Ls_JsonCodec())
    public static get instance(): ToolDetails_Ls_JsonCodec {
        return ToolDetails_Ls_JsonCodec.lazyInstance.value
    }
}

export class ToolDetails_Ls_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ToolDetails_Ls, writer: BaboonBinWriter): void {
        if (this !== ToolDetails_Ls_UEBACodec.lazyInstance.value) {
            ToolDetails_Ls_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.truncation === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                Truncation_UEBACodec.instance.encode(ctx, value.truncation, buffer);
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
                if (value.entryLimitReached === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeF64(buffer, value.entryLimitReached);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([9, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            if (value.truncation === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                Truncation_UEBACodec.instance.encode(ctx, value.truncation, writer);
            }
            if (value.entryLimitReached === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeF64(writer, value.entryLimitReached);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ToolDetails_Ls {
        if (this !== ToolDetails_Ls_UEBACodec .lazyInstance.value) {
            return ToolDetails_Ls_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const truncation = (!BinTools.readBool(reader) ? undefined : Truncation_UEBACodec.instance.decode(ctx, reader));
        const entryLimitReached = (!BinTools.readBool(reader) ? undefined : BinTools.readF64(reader));
        return new ToolDetails_Ls(
            truncation,
            entryLimitReached,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolDetails_Ls_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolDetails_Ls_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/[rites.tools/:#ToolDetails]#Ls'
    public baboonTypeIdentifier() {
        return ToolDetails_Ls_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'rites.tools/:#ToolDetails'
    public baboonAdtTypeIdentifier() {
        return ToolDetails_Ls_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ToolDetails_Ls_UEBACodec())
    public static get instance(): ToolDetails_Ls_UEBACodec {
        return ToolDetails_Ls_UEBACodec.lazyInstance.value
    }
}


export class ToolDetails_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ToolDetails): unknown {
        if (this !== ToolDetails_JsonCodec.lazyInstance.value) {
          return ToolDetails_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        if (value instanceof ToolDetails_Read) {
                return { "Read": ToolDetails_Read_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof ToolDetails_Bash) {
                return { "Bash": ToolDetails_Bash_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof ToolDetails_Edit) {
                return { "Edit": ToolDetails_Edit_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof ToolDetails_Grep) {
                return { "Grep": ToolDetails_Grep_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof ToolDetails_Find) {
                return { "Find": ToolDetails_Find_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof ToolDetails_Ls) {
                return { "Ls": ToolDetails_Ls_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
        throw new Error("Unhandled ADT branch: " + (value as {constructor?: {name?: string}}).constructor?.name);
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ToolDetails {
        if (this !== ToolDetails_JsonCodec .lazyInstance.value) {
            return ToolDetails_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        const key = Object.keys(obj)[0];
        switch (key) {
            case "Read": return ToolDetails_Read_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Bash": return ToolDetails_Bash_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Edit": return ToolDetails_Edit_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Grep": return ToolDetails_Grep_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Find": return ToolDetails_Find_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Ls": return ToolDetails_Ls_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
            default: throw new Error("Unknown ADT branch: " + key);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolDetails_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolDetails_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/:#ToolDetails'
    public baboonTypeIdentifier() {
        return ToolDetails_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'rites.tools/:#ToolDetails'
    public baboonAdtTypeIdentifier() {
        return ToolDetails_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ToolDetails_JsonCodec())
    public static get instance(): ToolDetails_JsonCodec {
        return ToolDetails_JsonCodec.lazyInstance.value
    }
}

export class ToolDetails_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ToolDetails, writer: BaboonBinWriter): void {
        if (this !== ToolDetails_UEBACodec.lazyInstance.value) {
            ToolDetails_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (value instanceof ToolDetails_Read) {
                BinTools.writeByte(writer, 0);
                ToolDetails_Read_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof ToolDetails_Bash) {
                BinTools.writeByte(writer, 1);
                ToolDetails_Bash_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof ToolDetails_Edit) {
                BinTools.writeByte(writer, 2);
                ToolDetails_Edit_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof ToolDetails_Grep) {
                BinTools.writeByte(writer, 3);
                ToolDetails_Grep_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof ToolDetails_Find) {
                BinTools.writeByte(writer, 4);
                ToolDetails_Find_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof ToolDetails_Ls) {
                BinTools.writeByte(writer, 5);
                ToolDetails_Ls_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
        throw new Error("Unhandled ADT branch: " + (value as {constructor?: {name?: string}}).constructor?.name);
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ToolDetails {
        if (this !== ToolDetails_UEBACodec .lazyInstance.value) {
            return ToolDetails_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return ToolDetails_Read_UEBACodec.instance.decode(ctx, reader)
                case 1: return ToolDetails_Bash_UEBACodec.instance.decode(ctx, reader)
                case 2: return ToolDetails_Edit_UEBACodec.instance.decode(ctx, reader)
                case 3: return ToolDetails_Grep_UEBACodec.instance.decode(ctx, reader)
                case 4: return ToolDetails_Find_UEBACodec.instance.decode(ctx, reader)
                case 5: return ToolDetails_Ls_UEBACodec.instance.decode(ctx, reader)
            default: throw new Error("Unknown ADT branch tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolDetails_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolDetails_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/:#ToolDetails'
    public baboonTypeIdentifier() {
        return ToolDetails_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'rites.tools/:#ToolDetails'
    public baboonAdtTypeIdentifier() {
        return ToolDetails_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ToolDetails_UEBACodec())
    public static get instance(): ToolDetails_UEBACodec {
        return ToolDetails_UEBACodec.lazyInstance.value
    }
}