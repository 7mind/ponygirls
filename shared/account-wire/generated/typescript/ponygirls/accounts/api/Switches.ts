import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'

export class Switches implements BaboonGeneratedLatest {
    private readonly _signup: boolean;
    private readonly _approval: boolean;
    private readonly _enrollment: boolean;
    private readonly _reset: boolean;

    constructor(signup: boolean, approval: boolean, enrollment: boolean, reset: boolean) {
        this._signup = signup
        this._approval = approval
        this._enrollment = enrollment
        this._reset = reset
    }

    public get signup(): boolean {
        return this._signup;
    }
    public get approval(): boolean {
        return this._approval;
    }
    public get enrollment(): boolean {
        return this._enrollment;
    }
    public get reset(): boolean {
        return this._reset;
    }

    public toJSON(): Record<string, unknown> {
        return {
            signup: this._signup,
            approval: this._approval,
            enrollment: this._enrollment,
            reset: this._reset
        };
    }

    public with(overrides: {signup?: boolean; approval?: boolean; enrollment?: boolean; reset?: boolean}): Switches {
        return new Switches(
            'signup' in overrides ? overrides.signup! : this._signup,
            'approval' in overrides ? overrides.approval! : this._approval,
            'enrollment' in overrides ? overrides.enrollment! : this._enrollment,
            'reset' in overrides ? overrides.reset! : this._reset
        );
    }

    public static fromPlain(obj: {signup: boolean; approval: boolean; enrollment: boolean; reset: boolean}): Switches {
        return new Switches(
            obj.signup,
            obj.approval,
            obj.enrollment,
            obj.reset
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Switches.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return Switches.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#Switches'
    public baboonTypeIdentifier() {
        return Switches.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return Switches.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return Switches.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return Switches.BaboonMinReaderVersions
    }
    public static jsonCodec(): Switches_JsonCodec {
        return Switches_JsonCodec.instance
    }
    public static binCodec(): Switches_UEBACodec {
        return Switches_UEBACodec.instance
    }
}

export class Switches_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Switches): unknown {
        if (this !== Switches_JsonCodec.lazyInstance.value) {
          return Switches_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "signup": value.signup,
            "approval": value.approval,
            "enrollment": value.enrollment,
            "reset": value.reset,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Switches {
        if (this !== Switches_JsonCodec .lazyInstance.value) {
            return Switches_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Switches (
            obj["signup"] as boolean,
            obj["approval"] as boolean,
            obj["enrollment"] as boolean,
            obj["reset"] as boolean,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Switches_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return Switches_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#Switches'
    public baboonTypeIdentifier() {
        return Switches_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Switches_JsonCodec())
    public static get instance(): Switches_JsonCodec {
        return Switches_JsonCodec.lazyInstance.value
    }
}

export class Switches_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Switches, writer: BaboonBinWriter): void {
        if (this !== Switches_UEBACodec.lazyInstance.value) {
            Switches_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.signup);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.approval);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.enrollment);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.reset);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeBool(writer, value.signup);
            BinTools.writeBool(writer, value.approval);
            BinTools.writeBool(writer, value.enrollment);
            BinTools.writeBool(writer, value.reset);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Switches {
        if (this !== Switches_UEBACodec .lazyInstance.value) {
            return Switches_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const signup = BinTools.readBool(reader);
        const approval = BinTools.readBool(reader);
        const enrollment = BinTools.readBool(reader);
        const reset = BinTools.readBool(reader);
        return new Switches(
            signup,
            approval,
            enrollment,
            reset,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Switches_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return Switches_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#Switches'
    public baboonTypeIdentifier() {
        return Switches_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Switches_UEBACodec())
    public static get instance(): Switches_UEBACodec {
        return Switches_UEBACodec.lazyInstance.value
    }
}